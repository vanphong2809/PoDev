---
id: art-security-fundamentals
slug: security-fundamentals
title: "Nền tảng bảo mật cho backend: CIA, phòng thủ nhiều lớp, quyền tối thiểu"
summary: "Bảo mật backend nhìn tổng thể: CIA, xác thực và phân quyền, ranh giới tin cậy và bề mặt tấn công, phòng thủ nhiều lớp, quyền tối thiểu, mặc định an toàn và không tin dữ liệu từ client."
topic: security
subtopic: "Nền tảng"
level: basic
readTimeMin: 27
tags: [security-basics, cia, authentication, authorization, defense-in-depth, least-privilege, attack-surface]
updatedAt: 2026-11-13
relatedQuestions: [q-security-07, q-security-08]
relatedArticles: [password-storage, session-authentication, https-tls-basics, authorization-models]
---

Lỗ hổng bảo mật hiếm khi đến từ một thuật toán mã hoá bị bẻ. Phần lớn đến từ những chỗ rất bình thường: API trả về đơn hàng của người khác khi đổi số id trong URL, endpoint quản trị quên bật xác thực, tài khoản database của ứng dụng có toàn quyền. Bài này xây nền cho cả chủ đề Security: các mục tiêu cần bảo vệ, cách nhìn hệ thống bằng con mắt kẻ tấn công, và vài nguyên tắc mà nếu áp dụng nhất quán sẽ chặn được phần lớn lỗi thường gặp.

## 1. Tổng quan: bảo mật backend là gì và tại sao cần

Mục này trả lời: bảo mật bảo vệ cái gì, khỏi ai, và vì sao một lập trình viên backend phải nghĩ về nó ngay từ khi viết endpoint đầu tiên.

### 1.1 Vấn đề cần giải quyết

Năm đầu vận hành, **ShopNow** gặp bốn sự cố, không cái nào cần kỹ năng tấn công cao:

- Một khách đổi `GET /api/orders/5001` thành `/api/orders/5002` và thấy tên, địa chỉ, số điện thoại của người khác. Code chỉ kiểm tra "đã đăng nhập", không kiểm tra "đơn này có phải của bạn không".
- Endpoint `/actuator/env` bị mở ra internet khi một lập trình viên bật toàn bộ endpoint Actuator để gỡ lỗi; mật khẩu kết nối tới cổng thanh toán nằm trong đó.
- Một lỗi SQL injection ở trang báo cáo cho phép đọc bảng `users`; vì tài khoản database của ứng dụng là chủ sở hữu mọi bảng, kẻ tấn công đọc được cả bảng của các module khác.
- API tạo đơn nhận `price` từ request body; một người sửa giá iPhone thành 1.000 đồng bằng công cụ chặn request.

Mỗi sự cố là một nguyên tắc cơ bản bị bỏ qua, và mỗi nguyên tắc sẽ được giải thích trong bài.

### 1.2 Bảo mật là gì

**Bảo mật thông tin** là bảo vệ ba thuộc tính của dữ liệu và hệ thống, viết tắt là **CIA**:

- **Confidentiality** (bí mật): chỉ người được phép mới đọc được dữ liệu.
- **Integrity** (toàn vẹn): dữ liệu không bị sửa trái phép, và nếu bị sửa thì phát hiện được.
- **Availability** (sẵn sàng): người dùng hợp lệ truy cập được khi cần.

Để bảo vệ CIA, hệ thống phải trả lời hai câu hỏi với mỗi request: **bạn là ai** (xác thực, *authentication*) và **bạn được làm gì** (phân quyền, *authorization*).

Hình dung một toà nhà văn phòng. Cổng có bảo vệ kiểm tra thẻ nhân viên (xác thực). Thẻ chỉ mở được tầng và phòng của bộ phận bạn (phân quyền). Phòng tài chính có thêm khoá riêng, két sắt có mã riêng (nhiều lớp). Nhân viên dọn vệ sinh có thẻ vào mọi tầng nhưng không mở được két (quyền tối thiểu). Camera ghi lại ai vào phòng nào (nhật ký). Toà nhà an toàn không phải vì cổng không thể vượt qua, mà vì vượt qua cổng vẫn chưa lấy được gì.

### 1.3 Dùng để làm gì

- **Bảo vệ dữ liệu khách hàng**: thông tin cá nhân, địa chỉ, lịch sử mua hàng; lộ ra là mất uy tín và có thể vi phạm pháp luật về dữ liệu cá nhân.
- **Bảo vệ tiền**: giá, mã giảm giá, số dư ví, hoàn tiền không bị sửa.
- **Giữ hệ thống chạy**: không để một người làm sập dịch vụ của mọi người.
- **Truy vết**: khi có sự cố, biết ai đã làm gì, lúc nào.

### 1.4 Khi nào cần nghĩ tới bảo mật

**Ngay từ endpoint đầu tiên.** Bảo mật thêm vào sau khó và tốn hơn nhiều: thêm kiểm tra sở hữu vào 200 endpoint đã có khó hơn viết đúng từ đầu. Mức độ đầu tư thì tuỳ rủi ro: trang giới thiệu tĩnh khác hẳn API thanh toán. Bảo mật cũng có giá (thêm bước đăng nhập, thêm độ trễ, thêm công vận hành); mục tiêu là rủi ro chấp nhận được, không phải "an toàn tuyệt đối".

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** không bắt buộc. Biết cơ bản về REST API trong Spring Boot (bài [REST API với Spring MVC](spring-mvc-rest-basics)) sẽ giúp đọc phần code dễ hơn.

- **Mục 2**: thuật ngữ.
- **Mục 3**: CIA và mối đe doạ; ranh giới tin cậy và bề mặt tấn công; xác thực và phân quyền trên đường đi của một request; phòng thủ nhiều lớp; quyền tối thiểu và mặc định an toàn; kiểm tra đầu vào và mã hoá đầu ra.
- **Mục 4**: lập danh sách bề mặt tấn công của ShopNow, cấu hình "mặc định từ chối", không tin dữ liệu từ client, kiểm tra quyền sở hữu, quyền tối thiểu cho database, không lộ thông tin qua lỗi và log.
- **Mục 5–6**: các bẫy; so sánh.
- **Mục 7**: cách trả lời phỏng vấn.

Các bài sau trong chủ đề đi sâu vào từng phần: [lưu mật khẩu](password-storage), [xác thực bằng session](session-authentication), [HTTPS và TLS](https-tls-basics), [mô hình phân quyền](authorization-models).

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Authentication** | Xác minh danh tính | Đăng nhập bằng mật khẩu, kiểm tra token |
| **Authorization** | Quyết định danh tính đó được làm gì | Chỉ chủ đơn mới xem được đơn |
| **Threat (mối đe doạ)** | Điều xấu có thể xảy ra | Đọc trộm thông tin khách hàng |
| **Vulnerability (lỗ hổng)** | Điểm yếu cho phép mối đe doạ thành hiện thực | Thiếu kiểm tra sở hữu đơn hàng |
| **Risk (rủi ro)** | Khả năng xảy ra nhân với mức thiệt hại | Cao với API thanh toán |
| **Attack surface** | Mọi điểm mà dữ liệu từ bên ngoài đi vào hệ thống | API công khai, webhook, file upload |
| **Trust boundary** | Ranh giới giữa vùng tin cậy và không tin cậy | Giữa trình duyệt và API |
| **Defense in depth** | Nhiều lớp phòng thủ độc lập | TLS, xác thực, phân quyền, quyền database |
| **Least privilege** | Chỉ cấp đúng quyền cần thiết | Tài khoản database chỉ đọc cho báo cáo |
| **Secure by default** | Cấu hình mặc định là an toàn | Mọi endpoint yêu cầu đăng nhập trừ khi mở rõ ràng |

**Mô hình tư duy:** mọi dữ liệu đi qua ranh giới tin cậy đều có thể do kẻ tấn công tạo ra, và mọi lớp phòng thủ đều có thể thất bại. Thiết kế sao cho một lớp thất bại không đồng nghĩa với mất tất cả.

## 3. Cơ chế hoạt động

Mục này đi qua cách nhìn một hệ thống backend từ góc bảo mật: mục tiêu cần bảo vệ, nơi kẻ tấn công có thể đi vào, và các lớp chặn họ lại.

### 3.1 CIA và các mối đe doạ tương ứng

Mỗi thuộc tính của CIA có những kiểu tấn công đặc trưng. Đặt câu hỏi theo từng thuộc tính giúp không bỏ sót:

| Thuộc tính | Câu hỏi | Mối đe doạ ở ShopNow | Biện pháp chính |
|---|---|---|---|
| Confidentiality | Ai đọc được dữ liệu này? | Đọc đơn của người khác, nghe lén mạng, lộ bản sao lưu | Phân quyền, TLS, mã hoá khi lưu |
| Integrity | Ai sửa được, có phát hiện được không? | Sửa giá trong request, sửa token, sửa số dư | Tính toán ở server, chữ ký, ràng buộc database, nhật ký |
| Availability | Hệ thống có bị làm sập không? | Gửi hàng nghìn request, upload file khổng lồ, truy vấn tốn tài nguyên | Rate limit, giới hạn kích thước, timeout |

Thêm hai thuộc tính hay được nhắc kèm: **xác thực nguồn gốc** (biết chắc dữ liệu đến từ ai) và **chống chối bỏ** (người đã làm không chối được, nhờ nhật ký và chữ ký).

Hệ quả thực tế: khi thiết kế một endpoint, hỏi ba câu "ai được đọc", "ai được sửa", "nếu bị gọi 10.000 lần mỗi giây thì sao". Ba câu đó bắt được phần lớn lỗi trước khi viết code.

### 3.2 Ranh giới tin cậy và bề mặt tấn công

**Ranh giới tin cậy** là nơi dữ liệu đi từ vùng bạn không kiểm soát sang vùng bạn kiểm soát. Với backend, vùng không kiểm soát gồm trình duyệt, ứng dụng mobile, hệ thống đối tác, và cả các service nội bộ khác nếu chúng có thể bị chiếm.

Những điều **client kiểm soát hoàn toàn**, dù giao diện có chặn hay không:

1. Mọi trường trong request body, query string, header, cookie.
2. Thứ tự và tần suất gọi API.
3. Việc bỏ qua kiểm tra phía giao diện: kiểm tra trong JavaScript hay trong ứng dụng mobile chỉ giúp trải nghiệm, không có giá trị bảo mật. Công cụ như Burp Suite hay `curl` gửi bất kỳ request nào.

**Bề mặt tấn công** là tập mọi điểm vào. Với ShopNow: API công khai, API quản trị, endpoint Actuator, webhook nhận từ cổng thanh toán, consumer Kafka (message có thể do service bị chiếm gửi), chức năng upload ảnh, chức năng "nhập URL ảnh" (server đi gọi URL do người dùng đưa), cổng kết nối database và Redis nếu lộ ra mạng.

Hai cách giảm rủi ro: **thu nhỏ bề mặt** (tắt endpoint không dùng, không mở cổng database ra internet) và **bảo vệ từng điểm vào** (xác thực, kiểm tra dữ liệu).

Hệ quả thực tế: giá, giảm giá, `userId`, vai trò người dùng **không bao giờ** được lấy từ request để quyết định nghiệp vụ. Danh tính lấy từ token hoặc session đã xác thực; giá tính ở server từ dữ liệu trong database.

### 3.3 Xác thực và phân quyền trên đường đi của một request

Mỗi request tới API trải qua hai quyết định, theo đúng thứ tự:

1. **Xác thực**: request mang bằng chứng danh tính (cookie phiên, token). Server kiểm tra bằng chứng hợp lệ, chưa hết hạn, chưa bị thu hồi. Thất bại thì trả **401 Unauthorized** (tên mã gây nhầm, thực chất nghĩa là "chưa xác thực").
2. **Phân quyền**: với danh tính đã biết, kiểm tra hành động này có được phép không. Thất bại thì trả **403 Forbidden**, hoặc **404** khi không muốn tiết lộ tài nguyên có tồn tại.

Phân quyền có hai mức, và lỗi thường nằm ở mức thứ hai:

- **Mức chức năng**: vai trò `CUSTOMER` được gọi `GET /api/orders/{id}`, chỉ `ADMIN` được gọi `/api/admin/**`.
- **Mức đối tượng**: khách 42 chỉ được xem **đơn của khách 42**. Kiểm tra này phụ thuộc dữ liệu, nên không cấu hình được một lần ở gateway; mỗi truy vấn phải mang điều kiện sở hữu. Thiếu kiểm tra này gọi là **IDOR** (Insecure Direct Object Reference), lỗ hổng đứng đầu danh sách OWASP API Security.

Sơ đồ dưới đây cho thấy một request xem đơn hàng đi qua các lớp kiểm tra:

```flow
title: Request xem đơn hàng đi qua các lớp kiểm tra
actors: Trình duyệt, Gateway, OrderService, PostgreSQL
Trình duyệt -> Gateway: GET /api/orders/5001 qua HTTPS, kèm token | TLS bảo vệ request trên đường truyền: không ai đọc hay sửa được giữa chừng.
Gateway -> Gateway: rate limit theo người dùng, giới hạn kích thước request | Lớp chống lạm dụng, chưa quan tâm request có hợp lệ không.
Gateway -> OrderService: chuyển tiếp request
OrderService -> OrderService: xác thực: kiểm tra chữ ký và hạn của token, lấy customerId = 42 | Token sai hoặc hết hạn: trả 401 ngay, không chạy logic nghiệp vụ.
OrderService -> OrderService: phân quyền mức chức năng: vai trò CUSTOMER được xem đơn | Thiếu vai trò: 403.
OrderService -> PostgreSQL: SELECT ... WHERE id = 5001 AND customer_id = 42 | Phân quyền mức đối tượng nằm ngay trong truy vấn; tham số được bind, không ghép chuỗi.
PostgreSQL --> OrderService: 1 dòng | Tài khoản database của service chỉ có quyền trên bảng của module đơn hàng.
OrderService --> Trình duyệt: 200, chỉ các trường khách được xem | Không trả trường nội bộ (ghi chú của nhân viên, mã kho).
```

Mỗi bước chặn một loại tấn công khác nhau; không bước nào thay thế được bước khác. Token hợp lệ không nói gì về quyền với đơn 5001; điều kiện `customer_id = 42` trong truy vấn mới là chỗ chặn IDOR.

Hệ quả thực tế: xác thực thường cấu hình một lần cho cả ứng dụng (Spring Security làm việc này, bài [Kiến trúc Spring Security](spring-security-architecture)); phân quyền mức đối tượng phải được nghĩ tới ở **mỗi** endpoint đọc hoặc sửa dữ liệu thuộc về ai đó.

### 3.4 Phòng thủ nhiều lớp

**Phòng thủ nhiều lớp** (*defense in depth*) là đặt nhiều cơ chế độc lập, sao cho kẻ tấn công phải vượt qua tất cả. Lý do: mọi lớp đều có thể có lỗi. Code có lỗi SQL injection; cấu hình có lúc bị mở nhầm; mật khẩu có lúc bị lộ. Các lớp điển hình cho một backend:

1. **Mạng**: database, Redis, Kafka chỉ nghe trong mạng nội bộ; chỉ load balancer mở ra internet.
2. **Đường truyền**: TLS cho mọi kết nối từ ngoài vào, và ngày càng nhiều cho kết nối nội bộ.
3. **Biên**: WAF, rate limit, giới hạn kích thước request.
4. **Xác thực và phân quyền** trong service.
5. **Kiểm tra dữ liệu và truy vấn an toàn**: kiểu, độ dài, danh sách giá trị cho phép; tham số hoá câu SQL.
6. **Quyền tối thiểu** cho tài khoản database, tài khoản cloud, container.
7. **Bảo vệ dữ liệu khi lưu**: mã hoá đĩa, mã hoá các cột đặc biệt nhạy cảm, băm mật khẩu.
8. **Phát hiện**: nhật ký kiểm toán, cảnh báo hành vi bất thường.

Sơ đồ sau cho thấy các lớp hoạt động khi một lớp đã thất bại: trang báo cáo có lỗi SQL injection.

```flow
title: Một lớp thất bại, các lớp sau vẫn hạn chế thiệt hại
actors: Kẻ tấn công, ReportService, PostgreSQL, Đội vận hành
Kẻ tấn công -> ReportService: GET /api/reports?sort=name;SELECT * FROM users | Lớp kiểm tra đầu vào bị thiếu: tham số sắp xếp được ghép thẳng vào SQL.
ReportService -> PostgreSQL: truy vấn bị tiêm chạy bằng tài khoản report_ro
PostgreSQL -x ReportService: permission denied for table users | Lớp quyền tối thiểu: tài khoản báo cáo chỉ đọc được các view thống kê.
ReportService --> Kẻ tấn công: 500 với thông báo chung, không có chi tiết lỗi SQL | Lớp xử lý lỗi: không lộ cấu trúc database cho kẻ tấn công dò tiếp.
ReportService -> Đội vận hành: log lỗi quyền truy cập bất thường kèm trace id | Lớp phát hiện: lỗi "permission denied" trên tài khoản ứng dụng là tín hiệu tấn công.
Đội vận hành -> ReportService: vá lỗi ghép chuỗi, chặn IP, rà soát log | Lỗ hổng vẫn phải sửa, nhưng chưa có dữ liệu nào bị lộ.
```

Nếu tài khoản database có toàn quyền và trang lỗi in nguyên câu SQL, cùng một lỗ hổng sẽ dẫn tới lộ toàn bộ bảng `users`, như sự cố thứ ba ở mục 1.1.

Hệ quả thực tế: đừng lý luận "lớp này đã có lớp kia bảo vệ nên không cần". Câu "gateway đã kiểm tra token rồi" không phải lý do để service bỏ kiểm tra; câu "đã dùng JPA rồi" không phải lý do để tài khoản database có quyền `DROP`.

### 3.5 Quyền tối thiểu và mặc định an toàn

**Quyền tối thiểu**: mỗi chủ thể (người dùng, service, tài khoản database, container) chỉ có đúng quyền cần cho việc của nó, trong thời gian cần. Áp dụng ở nhiều tầng:

- **Người dùng**: nhân viên chăm sóc khách hàng xem được đơn nhưng không hoàn tiền trên 5 triệu đồng.
- **Database**: service đơn hàng có `SELECT, INSERT, UPDATE` trên bảng của mình, không có `DELETE`, không có quyền trên bảng của module khác; tài khoản chạy migration tách riêng.
- **Cloud**: role của service chỉ đọc đúng một bucket, không phải `*`.
- **Container**: chạy bằng user không phải root, hệ thống file chỉ đọc nếu có thể.

**Mặc định an toàn** (*secure by default*): khi không ai cấu hình gì, hệ thống ở trạng thái an toàn. Một số mặc định của Spring Boot 3 theo hướng này:

1. Khi thêm `spring-boot-starter-security`, **mọi** endpoint yêu cầu xác thực; Boot sinh một người dùng mặc định với mật khẩu ngẫu nhiên in ra log (chỉ để phát triển).
2. Actuator chỉ mở endpoint `health` qua HTTP (`management.endpoints.web.exposure.include` mặc định là `health`); các endpoint như `env`, `heapdump` phải bật rõ ràng.
3. Trang lỗi mặc định không kèm stack trace và thông báo exception (`server.error.include-stacktrace` và `server.error.include-message` mặc định `never`).

Khi tự viết cấu hình, giữ cùng tinh thần: danh sách endpoint **được mở** là danh sách tường minh, mọi thứ còn lại yêu cầu xác thực (**từ chối mặc định**). Ngược lại, cấu hình kiểu "chặn `/admin/**`, còn lại cho qua" sẽ để lộ mọi endpoint mới mà người viết quên thêm vào danh sách chặn.

Hệ quả thực tế: sự cố Actuator ở mục 1.1 là một mặc định an toàn bị ghi đè bằng `include: "*"`. Ghi đè mặc định an toàn phải là quyết định có lý do, được review, và thường kèm một lớp bảo vệ khác (cổng quản trị riêng chỉ mở trong mạng nội bộ).

### 3.6 Kiểm tra đầu vào và mã hoá đầu ra

Hai việc bổ sung cho nhau, áp dụng ở hai đầu của dữ liệu:

**Kiểm tra đầu vào** ở ranh giới tin cậy, càng sớm càng tốt:

1. **Kiểu và định dạng**: id là số, email đúng định dạng, ngày hợp lệ.
2. **Độ dài và kích thước**: tên tối đa 100 ký tự, body tối đa 1 MB, danh sách tối đa 100 phần tử; chặn tấn công làm cạn tài nguyên.
3. **Danh sách cho phép** (*allowlist*) thay vì danh sách chặn: trường sắp xếp chỉ nhận `name`, `price`, `createdAt`; không cố liệt kê mọi chuỗi nguy hiểm.
4. **Quy tắc nghiệp vụ**: số lượng từ 1 đến 10, mã giảm giá còn hạn; kiểm tra ở service, vì phụ thuộc dữ liệu.

**Mã hoá đầu ra** theo ngữ cảnh nơi dữ liệu được dùng: dữ liệu không đáng tin chỉ trở nên nguy hiểm khi được **hiểu như lệnh** ở nơi nhận.

- Vào câu SQL: dùng tham số bind (`?`, `:name`), không ghép chuỗi.
- Vào trang HTML: escape theo ngữ cảnh (template engine làm sẵn); bài [XSS, CSRF, CORS](web-security-xss-csrf-cors).
- Vào log: loại bỏ ký tự xuống dòng để không giả mạo được dòng log.
- Vào lệnh hệ điều hành: tránh hoàn toàn nếu có thể; nếu không, truyền tham số dạng mảng, không qua shell.

Hệ quả thực tế: kiểm tra đầu vào giảm bề mặt tấn công nhưng không thay được mã hoá đầu ra. Một tên khách hàng hợp lệ như `O'Brien` vẫn phá câu SQL ghép chuỗi; giải pháp đúng là tham số bind, không phải cấm dấu nháy đơn.

## 4. Sử dụng trong thực tế

Phần này áp dụng các nguyên tắc cho ShopNow: lập danh sách bề mặt tấn công, cấu hình từ chối mặc định, xử lý dữ liệu từ client, kiểm tra quyền sở hữu, phân quyền database và xử lý lỗi.

### 4.1 Lập danh sách bề mặt tấn công

Trước khi sửa từng lỗi, ShopNow liệt kê mọi điểm vào và trạng thái bảo vệ của chúng:

| Điểm vào | Ai gọi | Xác thực | Rủi ro chính | Việc cần làm |
|---|---|---|---|---|
| `/api/**` công khai | Web, mobile | Token người dùng | IDOR, sửa giá | Kiểm tra sở hữu, tính giá ở server |
| `/api/admin/**` | Nhân viên | Token + vai trò | Leo thang quyền | Vai trò rõ ràng, nhật ký kiểm toán |
| `/actuator/**` | Hệ thống giám sát | Không | Lộ cấu hình, heap dump | Cổng quản trị riêng, chỉ mở `health`, `prometheus` |
| `/webhooks/payment` | Cổng thanh toán | Chữ ký HMAC | Giả mạo thông báo đã thanh toán | Kiểm tra chữ ký và thời điểm |
| Upload ảnh sản phẩm | Người bán | Token | File độc, file quá lớn | Giới hạn kích thước, kiểm tra loại, lưu ngoài thư mục web |
| Consumer Kafka | Service nội bộ | Mạng nội bộ | Message giả từ service bị chiếm | Kiểm tra schema, ACL của Kafka |

Bảng này được review mỗi khi thêm tính năng có điểm vào mới. Chỉ riêng việc lập bảng đã phát hiện Actuator đang mở và webhook chưa kiểm tra chữ ký.

### 4.2 Từ chối mặc định với Spring Security

```java
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/api/products/**").permitAll()   // danh mục công khai
                .requestMatchers("/api/auth/login", "/api/auth/register").permitAll()
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                .anyRequest().authenticated())                                     // mọi thứ khác: phải đăng nhập
            .oauth2ResourceServer(rs -> rs.jwt(Customizer.withDefaults()));
        return http.build();
    }
}
```

```yaml
management:
  server:
    port: 8081                         # Actuator chạy trên cổng riêng, không qua load balancer công khai
  endpoints:
    web:
      exposure:
        include: health,prometheus     # danh sách tường minh, không dùng "*"
```

Các điểm quyết định:

1. **`anyRequest().authenticated()` đứng cuối**: endpoint mới thêm mà quên cấu hình sẽ yêu cầu đăng nhập, không bị mở.
2. **`permitAll` chỉ cho đúng phương thức và đường dẫn cần**: `GET /api/products/**` công khai, nhưng `POST /api/products` (người bán tạo sản phẩm) vẫn cần xác thực.
3. **Actuator trên cổng 8081** chỉ mở trong mạng nội bộ; Prometheus đọc qua cổng này. Đây là lớp mạng bổ sung cho lớp cấu hình.

Kiểm chứng bằng test gọi một endpoint không có trong danh sách mở mà không mang token, kỳ vọng 401 (bài [Kiến trúc Spring Security](spring-security-architecture) trình bày cách test).

### 4.3 Không tin dữ liệu từ client

API tạo đơn cũ nhận cả `customerId` và `price` từ body. Phiên bản sửa chỉ nhận những gì khách được quyền chọn:

```java
public record PlaceOrderRequest(
        @NotEmpty @Size(max = 50) List<@Valid Line> lines,
        @NotNull Long addressId,
        @Size(max = 20) @Pattern(regexp = "[A-Z0-9]*") String voucherCode) {

    public record Line(@NotNull Long productId, @Min(1) @Max(10) int quantity) {}
}

@PostMapping("/api/orders")
public ResponseEntity<OrderView> place(@Valid @RequestBody PlaceOrderRequest req,
                                       @AuthenticationPrincipal Jwt jwt) {
    long customerId = Long.parseLong(jwt.getSubject());           // danh tính lấy từ token đã kiểm tra
    Order order = orderService.place(customerId, req);            // giá lấy từ database, voucher kiểm tra ở server
    return ResponseEntity.status(HttpStatus.CREATED).body(OrderView.from(order));
}
```

Các điểm quyết định:

1. **Không có trường `customerId`, `price`, `status` trong request**: không thể gửi giá trị sai vì không có chỗ để gửi. Jackson bỏ qua trường lạ theo mặc định của Spring Boot; nếu muốn từ chối hẳn request có trường lạ, bật `spring.jackson.deserialization.fail-on-unknown-properties=true`.
2. **Giới hạn kích thước ở mọi nơi**: tối đa 50 dòng, số lượng 1–10, mã giảm giá tối đa 20 ký tự gồm chữ hoa và số.
3. **`addressId` vẫn phải kiểm tra sở hữu** ở service: khách gửi id địa chỉ của người khác là một dạng IDOR khác (mục 4.4).
4. **Trả `OrderView`**, không trả entity: entity có thể chứa trường nội bộ không nên lộ ra.

### 4.4 Kiểm tra quyền sở hữu ở truy vấn

```java
public interface OrderRepository extends JpaRepository<Order, Long> {
    Optional<Order> findByIdAndCustomerId(Long id, Long customerId);
}

@GetMapping("/api/orders/{id}")
public OrderView get(@PathVariable long id, @AuthenticationPrincipal Jwt jwt) {
    long customerId = Long.parseLong(jwt.getSubject());
    return orderRepository.findByIdAndCustomerId(id, customerId)
            .map(OrderView::from)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
}
```

Các điểm quyết định:

1. **Điều kiện sở hữu nằm trong truy vấn**, không phải "đọc ra rồi so sánh": không thể quên bước so sánh, và không đọc dữ liệu của người khác vào bộ nhớ.
2. **Trả 404 thay vì 403**: không cho kẻ tấn công biết đơn 5002 có tồn tại; nếu không, họ dò được số đơn của cả hệ thống.
3. **Kiểm chứng bằng test với hai người dùng**: tạo đơn cho khách A, gọi bằng token của khách B, kỳ vọng 404. Test kiểu này nên có cho mọi endpoint theo id.

Với hệ thống nhiều vai trò (người bán, nhân viên), kiểm tra sở hữu phức tạp hơn; bài [Mô hình phân quyền](authorization-models) trình bày cách tổ chức.

### 4.5 Quyền tối thiểu cho tài khoản database

```sql
-- tài khoản chạy migration: sở hữu schema, chỉ dùng khi deploy
CREATE ROLE order_migrator LOGIN PASSWORD '...';
ALTER SCHEMA orders OWNER TO order_migrator;

-- tài khoản ứng dụng: chỉ thao tác dữ liệu, không đổi cấu trúc, không xoá
CREATE ROLE order_app LOGIN PASSWORD '...';
GRANT USAGE ON SCHEMA orders TO order_app;
GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA orders TO order_app;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA orders TO order_app;
ALTER DEFAULT PRIVILEGES FOR ROLE order_migrator IN SCHEMA orders
    GRANT SELECT, INSERT, UPDATE ON TABLES TO order_app;

-- tài khoản báo cáo: chỉ đọc các view thống kê
CREATE ROLE report_ro LOGIN PASSWORD '...';
GRANT USAGE ON SCHEMA reporting TO report_ro;
GRANT SELECT ON ALL TABLES IN SCHEMA reporting TO report_ro;
```

Các điểm quyết định:

1. **Hai tài khoản cho một service**: Flyway chạy bằng `order_migrator` (cấu hình `spring.flyway.user`), ứng dụng chạy bằng `order_app`. Lỗi SQL injection trong ứng dụng không thể `DROP TABLE`.
2. **`ALTER DEFAULT PRIVILEGES`**: bảng do migration tạo sau này tự động cấp quyền cho `order_app`, không phải nhớ cấp tay.
3. **Không có `DELETE`**: đơn hàng được huỷ bằng cách đổi trạng thái; nếu thật sự cần xoá (dọn dữ liệu cũ), job riêng chạy bằng tài khoản riêng.
4. Mật khẩu ở đây rút gọn; trong thực tế lấy từ hệ thống quản lý bí mật (bài [Mã hoá và quản lý bí mật](cryptography-secrets)).

### 4.6 Không lộ thông tin qua lỗi và log

```java
@RestControllerAdvice
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception e) {
        log.error("Unhandled error", e);                                     // chi tiết chỉ vào log nội bộ
        ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR);
        pd.setTitle("Đã có lỗi xảy ra");                                     // thông báo chung cho client
        return pd;
    }
}
```

Quy tắc đi kèm:

1. **Client chỉ nhận thông báo chung** và một mã để tra cứu (trace id); stack trace, câu SQL, tên bảng chỉ vào log.
2. **Log không chứa bí mật**: mật khẩu, token, số thẻ, header `Authorization`. Không log nguyên request body của endpoint đăng nhập hay thanh toán.
3. **Thông báo đăng nhập thất bại giống nhau** cho "sai email" và "sai mật khẩu", để không dò được email nào đã đăng ký (bài [Lưu mật khẩu](password-storage)).

Kiểm chứng: test gọi endpoint gây lỗi, kiểm tra body không chứa `Exception`, `SQL`, tên package; quét log mẫu tìm chuỗi `Bearer `, `password`.

## 5. Bẫy thường gặp và sự cố

### 5.1 Tin dữ liệu từ client

- **Triệu chứng:** đơn hàng với giá sai, người dùng tự gán vai trò quản trị, thao tác thay người khác.
- **Nguyên nhân:** lấy `price`, `role`, `userId` từ request; kiểm tra chỉ ở giao diện.
- **Cách phát hiện:** review mọi DTO request, tìm trường không phải lựa chọn của người dùng; thử gửi request sửa tay bằng `curl`.
- **Cách sửa:** danh tính từ token, giá và trạng thái tính ở server, DTO chỉ chứa trường người dùng được chọn.

### 5.2 Chỉ kiểm tra "đã đăng nhập"

- **Triệu chứng:** đổi id trong URL thấy dữ liệu của người khác.
- **Nguyên nhân:** thiếu phân quyền mức đối tượng.
- **Cách phát hiện:** test với hai người dùng cho mọi endpoint có id; công cụ quét IDOR.
- **Cách sửa:** điều kiện sở hữu trong truy vấn, trả 404.

### 5.3 Endpoint quản trị và Actuator mở

- **Triệu chứng:** `/actuator/env`, `/actuator/heapdump` truy cập được từ internet.
- **Nguyên nhân:** `exposure.include: "*"` để gỡ lỗi rồi quên.
- **Cách sửa:** danh sách endpoint tường minh, cổng quản trị riêng, kiểm tra từ bên ngoài trong pipeline.

### 5.4 Thông báo lỗi lộ chi tiết

- **Triệu chứng:** response chứa stack trace, câu SQL, phiên bản thư viện.
- **Cách sửa:** handler lỗi chung, mặc định `never` của Boot, test kiểm tra nội dung lỗi.

:::pitfall Bảo mật nhờ che giấu
Đổi đường dẫn quản trị thành `/x7k2-admin` hay không ghi API vào tài liệu không phải là bảo vệ: đường dẫn lộ qua ứng dụng mobile, log, lịch sử trình duyệt. Che giấu chỉ được phép là một lớp phụ, không thay cho xác thực và phân quyền.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Quyết định | Lựa chọn A | Lựa chọn B | Chọn theo |
|---|---|---|---|
| Mặc định endpoint | Từ chối, mở tường minh | Cho qua, chặn tường minh | Gần như luôn chọn A |
| Không tìm thấy hay không có quyền | Trả 404 | Trả 403 | 404 cho tài nguyên của người khác; 403 khi người dùng biết tài nguyên tồn tại (chức năng quản trị) |
| Kiểm tra đầu vào | Danh sách cho phép | Danh sách chặn | Cho phép, trừ khi tập hợp hợp lệ quá lớn |
| Số tài khoản database | Một cho tất cả | Tách theo vai trò | Tách khi có dữ liệu nhạy cảm hoặc nhiều module |
| Mức đầu tư bảo mật | Theo rủi ro từng chức năng | Đồng đều | Theo rủi ro: thanh toán, dữ liệu cá nhân trước |

Mỗi lớp bảo mật có giá: thêm bước cho người dùng, thêm cấu hình, thêm thời gian phát triển. Nguyên tắc không phải "càng nhiều càng tốt" mà là không để một lỗi đơn lẻ dẫn tới thiệt hại lớn.

## 7. Góc phỏng vấn

:::interview "Authentication và authorization khác nhau thế nào? CIA là gì?"
Authentication xác minh bạn là ai (mật khẩu, token), thất bại trả 401; authorization quyết định bạn được làm gì, thất bại trả 403 hoặc 404. Phân quyền có hai mức: chức năng (vai trò được gọi endpoint) và đối tượng (đơn này có phải của bạn); thiếu mức đối tượng là IDOR. CIA là ba mục tiêu: confidentiality (chỉ người được phép đọc), integrity (không bị sửa trái phép), availability (truy cập được khi cần), mỗi mục có mối đe doạ và biện pháp riêng.
:::

:::interview "Phòng thủ nhiều lớp và quyền tối thiểu áp dụng cho một backend Spring Boot thế nào?"
Nhiều lớp độc lập: mạng nội bộ cho database, TLS, rate limit ở biên, xác thực và phân quyền trong service (không chỉ ở gateway), kiểm tra đầu vào và tham số hoá SQL, quyền database tối thiểu, mã hoá khi lưu, nhật ký và cảnh báo. Quyền tối thiểu: tài khoản database của ứng dụng không có DDL hay quyền trên bảng module khác, migration dùng tài khoản riêng, Actuator chỉ mở `health`, container không chạy root, cấu hình từ chối mặc định. Ví dụ hay: SQL injection bị chặn ở lớp quyền database dù lớp kiểm tra đầu vào đã thất bại.
:::

## Key takeaways

- Bảo mật bảo vệ CIA: bí mật, toàn vẹn, sẵn sàng; hỏi "ai đọc, ai sửa, gọi 10.000 lần thì sao" cho mỗi endpoint.
- Mọi thứ client gửi đều có thể bị sửa; danh tính lấy từ token, giá và trạng thái tính ở server.
- Xác thực trả lời "bạn là ai", phân quyền trả lời "được làm gì"; kiểm tra sở hữu đối tượng ở mọi endpoint có id.
- Phòng thủ nhiều lớp: một lớp thất bại không được dẫn tới mất tất cả.
- Quyền tối thiểu và từ chối mặc định cho người dùng, tài khoản database, endpoint, container.
