---
id: art-system-design-flash-sale
slug: system-design-flash-sale
title: "Case study flash sale: chống bán vượt, giữ chỗ có hạn và khoá nóng"
summary: "Thiết kế flash sale bán 1.000 sản phẩm cho 1 triệu người: phễu lọc nhiều lớp, cổng tồn kho nguyên tử trên Redis, hàng đợi tạo đơn, database là nguồn sự thật, giữ chỗ có hạn và giải phóng khi quá hạn."
topic: system-design
subtopic: "Chuyên gia"
level: expert
readTimeMin: 31
tags: [flash-sale, inventory, overselling, hot-key, redis, lua, kafka, reservation]
updatedAt: 2026-11-13
relatedQuestions: [q-system-design-32, q-system-design-33, q-system-design-34]
relatedArticles: [system-design-message-queues, system-design-saga-outbox, distributed-rate-limiter, system-design-ride-hailing, system-design-resilience-payments-booking]
---

Flash sale là bài toán mà mọi lựa chọn sai đều lộ ra trong vài giây: 1 triệu người bấm "Mua" đúng 20:00 cho 1.000 chiếc điện thoại. Bán vượt một chiếc là mất tiền và mất uy tín; database sập là mất cả sự kiện; khách giữ chỗ rồi không trả tiền mà suất không bao giờ quay lại là bán thiếu. Bài này thiết kế flash sale ngày 11.11 của ShopNow theo từng lớp, dùng lại những gì đã có ở các bài trước: rate limiter, cache, message queue, idempotency, saga.

## 1. Tổng quan: flash sale khác bán hàng bình thường ở đâu

Mục này trả lời: tải của flash sale có hình dạng gì, những bảo đảm nào bắt buộc, và vì sao kiến trúc bán hàng bình thường không chịu nổi.

### 1.1 Vấn đề cần giải quyết

Năm ngoái, ShopNow chạy flash sale bằng luồng đặt hàng bình thường: request mua đi thẳng tới order service, trừ tồn kho bằng `UPDATE products SET stock = stock - 1 WHERE id = ? AND stock > 0`. Lúc 20:00:

- 180.000 request mỗi giây đổ vào **một dòng** trong bảng `products`. Các transaction xếp hàng chờ khoá dòng, pool connection cạn trong 2 giây, mọi trang khác của ShopNow (kể cả trang không liên quan đến sale) trả lỗi 503.
- Một service khác trừ tồn kho bằng cách đọc rồi ghi ở tầng ứng dụng: bán ra 1.037 chiếc cho 1.000 chiếc có thật.
- 140 khách giữ được suất nhưng không thanh toán; suất của họ bị khoá tới hết ngày, sale kết thúc với 140 chiếc chưa bán dù hàng nghìn người khác vẫn đang chờ.

### 1.2 Flash sale là gì về mặt hệ thống

Về nghiệp vụ, flash sale là bán một **số lượng nhỏ cố định** hàng giảm giá sâu trong **thời điểm bắt đầu biết trước**. Về hệ thống, nó có ba đặc điểm hiếm khi gặp cùng lúc:

- **Tải dồn vào một thời điểm**: lưu lượng tăng hàng trăm lần trong vài giây, không có thời gian cho autoscaling phản ứng.
- **Tải dồn vào một khoá**: mọi request cùng tranh một bản ghi tồn kho (khoá nóng).
- **Tỉ lệ thành công cực thấp**: 1.000 trên 1 triệu, tức 99,9% request sẽ bị từ chối. Thiết kế đúng là **từ chối 99,9% ấy càng sớm, càng rẻ càng tốt**.

Hình dung một buổi bán vé hoà nhạc chỉ có 1.000 ghế, mở bán lúc 8 giờ sáng, 1 triệu người xếp hàng. Ban tổ chức không cho cả triệu người chen vào quầy vé. Họ phát số thứ tự ở cổng, chỉ cho vào khu vực quầy một nhóm nhỏ mỗi lần, đặt bảng "hết vé" ở cổng ngay khi hết, và giữ ghế cho ai đã chọn trong 10 phút để thanh toán; quá hạn thì ghế trả lại cho người kế tiếp.

### 1.3 Những bảo đảm bắt buộc

- **Không bán vượt**: số đơn thành công không bao giờ lớn hơn số hàng.
- **Không ảnh hưởng phần còn lại** của hệ thống: trang chủ, giỏ hàng, đơn thường vẫn chạy.
- **Mỗi khách tối đa N sản phẩm** (thường là 1).
- **Không bán thiếu kéo dài**: suất bị giữ mà không thanh toán phải quay lại.
- **Công bằng ở mức chấp nhận được**: người bấm sớm có cơ hội cao hơn; không cần công bằng tuyệt đối theo mili-giây.

### 1.4 Khi nào không cần thiết kế riêng

Khuyến mãi số lượng lớn (giảm 10% cho mọi đơn trong ngày) hay sale không có giờ bắt đầu cố định không tạo khoá nóng; luồng đặt hàng bình thường cùng autoscaling là đủ. Thiết kế trong bài này đáng chi phí khi có **tồn kho rất nhỏ so với số người tranh** và **thời điểm mở bán dồn**.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Message queue](system-design-message-queues), [Saga và outbox](system-design-saga-outbox), [Distributed rate limiter](distributed-rate-limiter), [Idempotency](system-design-idempotency).

- **Mục 2**: thuật ngữ.
- **Mục 3**: phễu lọc nhiều lớp; cổng tồn kho nguyên tử trên Redis; hàng đợi tạo đơn và database là nguồn sự thật; giữ chỗ có hạn và máy trạng thái; khoá nóng; khi Redis mất dữ liệu.
- **Mục 4**: ShopNow 11.11: yêu cầu và ước lượng, chuẩn bị trước giờ mở bán, script giữ chỗ và endpoint, consumer tạo đơn, giải phóng suất quá hạn, đối soát.
- **Mục 5–7**: các bẫy; so sánh phương án; vận hành ngày sự kiện.
- **Mục 8**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Bán vượt (overselling)** | Số đơn thành công vượt số hàng | 1.037 đơn cho 1.000 máy |
| **Suất (slot)** | Quyền mua một sản phẩm sale | Suất số 731 |
| **Giữ chỗ (reservation)** | Suất đã cấp cho một khách, chờ thanh toán, có hạn | Hạn 10 phút |
| **Cổng tồn kho** | Thành phần quyết định nhanh còn suất hay không | Bộ đếm trên Redis |
| **Nguồn sự thật** | Nơi quyết định cuối cùng, bền vững | Bảng `flash_sale_items` trong PostgreSQL |
| **Khoá nóng (hot key)** | Một khoá nhận phần lớn lưu lượng | `fs:{sale42}:stock` |
| **Phòng chờ (waiting room)** | Hàng đợi ảo trước khi vào trang mua | Cho vào 5.000 người mỗi giây |
| **Đối soát** | So khớp số liệu giữa các hệ thống sau sự kiện | Redis, đơn hàng, thanh toán |

**Mô hình tư duy:** flash sale là một **phễu**. Mỗi lớp từ chối phần lớn lưu lượng còn lại bằng cách rẻ nhất có thể, để lớp đắt nhất (database, thanh toán) chỉ nhận đúng số request có khả năng thành công. Lớp nhanh (Redis) quyết định gần đúng; lớp chậm (database) quyết định chắc chắn.

## 3. Cơ chế hoạt động

Mục này đi qua từng lớp của phễu, cách mỗi lớp giữ bảo đảm "không bán vượt", và cách giữ chỗ được giải phóng khi khách không thanh toán.

### 3.1 Hình dạng tải và phễu lọc

Với 1 triệu người chờ và 1.000 suất, lưu lượng tới từng lớp nếu thiết kế đúng:

| Lớp | Việc làm | Lưu lượng vào | Lưu lượng ra |
|---|---|---|---|
| CDN | Trang sản phẩm tĩnh, đồng hồ đếm ngược | Hàng triệu lượt xem | Không tới server |
| Edge, WAF, rate limiter | Chặn bot, giới hạn mỗi người dùng | 300.000 request/giây | 150.000 request/giây |
| Cờ "hết hàng" cục bộ | Từ chối ngay khi đã biết hết | 150.000 request/giây | Vài nghìn request/giây sau giây đầu |
| Cổng tồn kho Redis | Trừ suất nguyên tử, mỗi người một suất | Vài chục nghìn request/giây trong giây đầu | 1.000 giữ chỗ |
| Hàng đợi tạo đơn | Làm mượt | 1.000 giữ chỗ trong 1–2 giây | Theo tốc độ database chịu được |
| Database | Nguồn sự thật, ràng buộc cuối | Vài trăm transaction/giây | 1.000 đơn chờ thanh toán |

Điều quan trọng không nằm ở con số chính xác mà ở **tỉ lệ**: database chỉ nhận khoảng 0,1% lưu lượng ban đầu. Mỗi lớp đều có thể sai một chút theo hướng **cho qua nhiều hơn** (Redis mất vài lệnh trừ, cờ cục bộ cập nhật trễ); lớp cuối cùng phải không bao giờ sai.

### 3.2 Cổng tồn kho nguyên tử trên Redis

Tồn kho sale được nạp sẵn vào Redis trước giờ mở bán. Mỗi request mua chạy một script Lua làm ba việc **nguyên tử**: kiểm tra khách chưa giữ suất, kiểm tra còn suất, trừ suất và ghi nhận khách.

```flow
title: Request mua: trừ suất trên Redis, xếp hàng tạo đơn
actors: Khách, FlashSaleService, Redis, Kafka và OrderService
Khách -> FlashSaleService: POST /flash-sales/42/reservations | Đã qua rate limiter theo người dùng ở gateway.
FlashSaleService -> FlashSaleService: cờ "hết hàng" cục bộ của sale 42: chưa bật | Nếu đã bật: trả 409 ngay, không gọi Redis.
FlashSaleService -> Redis: EVALSHA reserve fs:{sale42}:stock fs:{sale42}:buyers user=7781 | Hai khoá cùng hash tag nên nằm cùng slot trên Cluster.
Redis -> Redis: SISMEMBER buyers: chưa có; GET stock: 270; DECR; SADD buyers | Chạy liền một mạch: hai khách không thể cùng lấy suất cuối.
Redis --> FlashSaleService: 270: giữ được suất
FlashSaleService -> Kafka và OrderService: CreateFlashOrder{reservationId 42:7781}, key = sale 42, chờ ack | Chỉ khoảng 1.000 message: chờ ack đồng bộ là chấp nhận được.
FlashSaleService --> Khách: 202 "Đang giữ chỗ", kèm đường dẫn theo dõi trạng thái | Chưa nói "mua thành công": database chưa xác nhận.
Kafka và OrderService -> Kafka và OrderService: tạo đơn chờ thanh toán, trừ tồn kho có điều kiện | Tốc độ do consumer quyết định, không do lưu lượng của khách.
```

Ba bảo đảm của lớp này:

1. **Không hai khách cùng lấy suất cuối**: Redis chạy script tuần tự; giữa `GET` và `DECR` không lệnh nào chen vào (cùng lý do như rate limiter, bài [Distributed rate limiter](distributed-rate-limiter), mục 3.6).
2. **Mỗi khách một suất**: tập `buyers` được kiểm tra và ghi cùng script; bấm liên tục hay gửi lại cũng chỉ một suất.
3. **Hết là biết ngay**: script trả 0, service bật cờ "hết hàng" cục bộ; các request sau trên node đó bị từ chối trong bộ nhớ, không tốn một lần gọi Redis.

### 3.3 Hàng đợi tạo đơn và database là nguồn sự thật

Redis nhanh nhưng không phải nơi giữ sự thật về tiền và hàng: nó có thể mất các lệnh ghi gần nhất khi chuyển đổi sang bản sao (sao chép bất đồng bộ), và không tham gia transaction với bảng đơn hàng. Vì vậy mỗi suất đã giữ trên Redis trở thành một **yêu cầu tạo đơn** trong hàng đợi, và consumer tạo đơn trong database với **ràng buộc cuối cùng**:

```sql
UPDATE flash_sale_items
SET reserved = reserved + 1
WHERE sale_id = 42 AND reserved < total;     -- 0 dòng nghĩa là database nói đã hết
```

Câu lệnh này là bảo đảm "không bán vượt" thật sự: dù Redis sai, database không bao giờ cho `reserved` vượt `total`. Kafka được dùng vì ba lý do:

1. **Làm mượt**: sự kiện 11.11 có 50 deal mở cùng lúc, mỗi deal 1.000 suất, tức 50.000 yêu cầu tạo đơn trong vài giây đầu; consumer xử lý theo tốc độ database chịu được.
2. **Tách lỗi**: order service chậm hay khởi động lại thì yêu cầu nằm chờ trong Kafka, không mất, không làm chậm luồng giữ chỗ.
3. **Tuần tự theo sale**: message dùng `sale_id` làm khoá, nên mọi yêu cầu của cùng một sale vào cùng một partition và được xử lý tuần tự. Dòng `flash_sale_items` của sale đó không bị nhiều transaction tranh khoá cùng lúc; các sale khác nhau chạy song song ở các partition khác.

Consumer phải **idempotent**: Kafka giao ít nhất một lần, nên mã giữ chỗ (`42:7781`) là khoá chính của bản ghi giữ chỗ, message trùng thì `INSERT ... ON CONFLICT DO NOTHING` bỏ qua (bài [Idempotency](system-design-idempotency)).

### 3.4 Giữ chỗ có hạn và máy trạng thái

Mỗi giữ chỗ trong database đi theo máy trạng thái:

```text
PENDING_PAYMENT --thanh toán thành công--> PAID
PENDING_PAYMENT --quá hạn 10 phút-------> EXPIRED   (giải phóng suất)
PENDING_PAYMENT --database báo hết------> REJECTED  (Redis đã cho qua nhầm)
```

Mọi chuyển trạng thái là **cập nhật có điều kiện** `WHERE status = 'PENDING_PAYMENT'`. Khi hai sự kiện tranh nhau (thanh toán thành công tới đúng lúc job quét quá hạn chạy), chỉ một lệnh cập nhật được một dòng; bên thua biết mình thua và xử lý phần bù: thanh toán tới sau khi đã hết hạn thì **hoàn tiền tự động**. Đây là một saga nhỏ: giữ suất, tạo đơn, thanh toán, và bù trừ khi thất bại (bài [Saga và outbox](system-design-saga-outbox)).

Khi một giữ chỗ hết hạn, suất phải quay lại **cả hai nơi**: `reserved - 1` trong database, và `stock + 1`, xoá khách khỏi tập `buyers` trên Redis. Cờ "hết hàng" cục bộ ở các node có thời hạn ngắn (2 giây) để suất vừa trả lại có người lấy được.

### 3.5 Khoá nóng: một khoá, hàng chục nghìn request mỗi giây

Toàn bộ request của một deal rơi vào cặp khoá `fs:{sale42}:*`, tức **một shard Redis**. Một shard xử lý khoảng 100.000 lần gọi script đơn giản mỗi giây; trong giây đầu, trước khi cờ "hết hàng" bật, deal nóng nhất có thể nhận gần mức đó. Ba kỹ thuật:

1. **Cờ "hết hàng" cục bộ**: quan trọng nhất. Deal 1.000 suất thường hết trong 1–3 giây; sau đó gần như toàn bộ lưu lượng bị chặn trong bộ nhớ của service.
2. **Chia tồn kho thành nhiều khoá**: 1.000 suất chia thành 10 khoá con, mỗi khoá 100 suất, hash tag khác nhau nên nằm ở các shard khác nhau; khách được ánh xạ tới khoá con theo `hash(userId) mod 10`, khoá con hết thì thử khoá kế tiếp. Tập `buyers` cũng chia theo cùng hàm băm để "mỗi khách một suất" vẫn kiểm tra được trong một script. Cái giá: khi các khoá con hết không đều, khách có thể bị báo hết trong khi khoá khác còn vài suất, cần một vòng thử các khoá còn lại.
3. **Cấp trước suất cho từng node**: mỗi node của FlashSaleService nhận trước một phần suất trong bộ nhớ (như token leasing). Không gọi Redis ở mỗi request, nhưng node chết là mất suất đang giữ trong bộ nhớ, phải đối soát và trả lại; hợp khi lưu lượng vượt xa sức một shard.

Ở database, khoá nóng là dòng `flash_sale_items`; hàng đợi theo `sale_id` (mục 3.3) đã biến tranh chấp khoá thành xử lý tuần tự với vài trăm transaction ngắn mỗi giây, nằm trong khả năng của PostgreSQL.

### 3.6 Khi Redis sai hoặc mất dữ liệu

Hai tình huống và cách phễu tự bảo vệ:

- **Redis cho qua nhiều hơn số hàng** (mất vài lệnh `DECR` khi chuyển đổi bản chính, hoặc nạp sai số lượng): các yêu cầu thừa tới database, `UPDATE ... WHERE reserved < total` trả 0 dòng, giữ chỗ chuyển `REJECTED`, khách nhận "rất tiếc, đã hết". Consumer cũng đặt `stock = 0` trên Redis để chặn các request tiếp theo. Không bán vượt; trải nghiệm hơi tệ cho một nhóm nhỏ. Đây là lý do luồng giữ chỗ trả "Đang giữ chỗ", không phải "Mua thành công".
- **Redis cho qua ít hơn** (suất bị trừ nhưng message tạo đơn không gửi được): suất bị "rò". Service gửi Kafka và **chờ ack**; gửi thất bại thì chạy script trả suất. Còn lại thì job đối soát định kỳ đặt lại `stock = total − reserved` theo database trong lúc sale diễn ra.
- **Redis chết hẳn**: lớp cổng không còn; chuyển sale sang trạng thái "tạm dừng" bằng công tắc tắt khẩn cấp và báo khách, thay vì để toàn bộ lưu lượng đổ vào database. Fail-closed là lựa chọn đúng ở đây (khác rate limiter của API thường).

### 3.7 Phòng chờ và công bằng

Rate limiter theo người dùng chặn được người bấm quá nhanh, nhưng 1 triệu người, mỗi người 5 request mỗi giây vẫn là quá nhiều. **Phòng chờ** (waiting room) đặt một hàng đợi ảo **trước** trang mua:

1. Khi khách mở trang sale trong khoảng vài phút trước giờ mở bán, họ nhận một **vé** có ký số (chứa thời điểm vào phòng chờ, id người dùng, thời hạn), được cấp ở edge mà không cần chạm tới database.
2. Lúc 20:00, hệ thống **xáo trộn ngẫu nhiên** thứ tự những người đã vào phòng chờ trước giờ mở bán (ai tới trước 20:00 đều có cơ hội như nhau, không phụ thuộc mạng ai nhanh hơn vài mili-giây), còn người tới sau 20:00 xếp sau theo thứ tự tới.
3. Một bộ điều khiển cho vào trang mua theo **tốc độ cố định** (ví dụ 5.000 người mỗi giây), tăng giảm theo sức chịu của các lớp phía sau. Người được vào nhận một token có hạn ngắn; endpoint giữ chỗ chỉ chấp nhận request có token hợp lệ.
4. Khi Redis báo deal đã hết, phòng chờ thông báo cho những người còn lại ngay, thay vì để họ chờ vô ích.

Phòng chờ đổi **độ trễ của khách** (chờ vài chục giây) lấy **lưu lượng có kiểm soát** phía sau và một cảm giác công bằng rõ ràng hơn (có số thứ tự, có thời gian chờ ước tính). Nó cũng là lớp chống bot hiệu quả: bot phải có tài khoản hợp lệ và vé hợp lệ, không thể bắn trực tiếp vào endpoint giữ chỗ.

Không phải sự kiện nào cũng cần phòng chờ: với vài chục nghìn người tham gia, rate limiter và cờ "hết hàng" là đủ. ShopNow chỉ bật phòng chờ cho các deal được dự báo có trên 200.000 người quan tâm (dựa trên số người bấm "nhắc tôi" trước sự kiện).

## 4. Sử dụng trong thực tế

Phần này cài đặt flash sale 11.11 của ShopNow: ước lượng, chuẩn bị trước giờ mở bán, mã của từng lớp, giải phóng suất quá hạn, và đối soát.

### 4.1 Yêu cầu và ước lượng

- 50 deal mở lúc 20:00, mỗi deal 200–2.000 suất, tổng 50.000 suất; mỗi khách tối đa 1 suất mỗi deal.
- Khoảng 1 triệu người dùng trực tuyến lúc 20:00; mỗi người bấm vài lần, ứng dụng tự gửi lại khi chậm: đỉnh **300.000 request mua mỗi giây** ở gateway trong 5 giây đầu.
- Hạn thanh toán 10 phút; hết hạn thì suất quay lại.
- Phần còn lại của ShopNow phải giữ SLO bình thường.

Từ đó: mọi lớp sau gateway phải được định cỡ cho lưu lượng **sau** rate limiter; database được định cỡ cho 50.000 đơn trong vài phút, không phải 300.000 request mỗi giây.

### 4.2 Chuẩn bị trước giờ mở bán

1. **Trang sale tĩnh trên CDN**: thông tin sản phẩm, giá, đồng hồ đếm ngược dựa trên giờ server (trả trong một API nhẹ), nút "Mua" chỉ bật khi tới giờ. Trang không gọi API tồn kho mỗi giây; số "còn lại" hiển thị được cập nhật theo chu kỳ từ cache.
2. **Phòng chờ** (tuỳ quy mô): khi lưu lượng vượt ngưỡng, khách nhận một vé có thứ tự và được cho vào trang mua theo tốc độ cố định. ShopNow dùng cho deal nóng nhất.
3. **Đăng ký trước** (tuỳ chọn): chỉ khách đã đăng ký và đã xác thực số điện thoại mới được mua; lọc bot từ trước và cho biết trước quy mô.
4. **Nạp tồn kho vào Redis** lúc 19:50 từ database: `SET fs:{sale42}:stock 1000`, xoá tập `buyers`. Kiểm tra lại bằng job đối soát.
5. **Tăng sẵn số instance** của gateway, FlashSaleService, consumer từ 19:30: autoscaling theo CPU phản ứng sau vài phút, quá muộn cho tải dồn trong vài giây.
6. **Rate limiter theo người dùng** ở gateway: 5 request mua mỗi giây mỗi người (bài [Distributed rate limiter](distributed-rate-limiter)); request chưa đăng nhập bị chặn hẳn ở endpoint mua.

### 4.3 Script giữ chỗ và endpoint

```lua
-- reserve.lua   KEYS[1] = fs:{sale42}:stock   KEYS[2] = fs:{sale42}:buyers   ARGV[1] = userId
if redis.call('SISMEMBER', KEYS[2], ARGV[1]) == 1 then
  return -1                                   -- khách đã giữ suất của deal này
end
local left = tonumber(redis.call('GET', KEYS[1]) or '0')
if left <= 0 then
  return 0                                    -- hết suất
end
redis.call('DECR', KEYS[1])
redis.call('SADD', KEYS[2], ARGV[1])
return left                                   -- số suất còn lại trước khi trừ, dùng làm số thứ tự

-- release.lua   cùng KEYS, ARGV[1] = userId
if redis.call('SREM', KEYS[2], ARGV[1]) == 1 then
  redis.call('INCR', KEYS[1])
  return 1
end
return 0                                      -- đã trả trước đó: không cộng hai lần
```

`release.lua` chỉ cộng suất khi thật sự xoá được khách khỏi tập, nên gọi lại nhiều lần (job chạy lại, message trùng) không làm tồn kho tăng sai.

```java
@RestController
@RequestMapping("/api/flash-sales")
public class FlashSaleController {
    private final StringRedisTemplate redis;
    private final RedisScript<Long> reserve = RedisScript.of(new ClassPathResource("lua/reserve.lua"), Long.class);
    private final RedisScript<Long> release = RedisScript.of(new ClassPathResource("lua/release.lua"), Long.class);
    private final KafkaTemplate<String, CreateFlashOrder> kafka;
    private final Cache<Long, Boolean> soldOut = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(2)).build();       // cờ cục bộ, tự tắt để suất trả lại có người lấy

    @PostMapping("/{saleId}/reservations")
    public ResponseEntity<ReservationResponse> reserve(@PathVariable long saleId,
                                                       @AuthenticationPrincipal ShopUser user) {
        if (soldOut.getIfPresent(saleId) != null) {
            return ResponseEntity.status(409).body(ReservationResponse.soldOut());
        }
        List<String> keys = List.of("fs:{sale" + saleId + "}:stock", "fs:{sale" + saleId + "}:buyers");
        Long r = redis.execute(reserve, keys, String.valueOf(user.id()));
        if (r == 0) {
            soldOut.put(saleId, true);
            return ResponseEntity.status(409).body(ReservationResponse.soldOut());
        }
        if (r == -1) {
            return ResponseEntity.status(409).body(ReservationResponse.alreadyReserved());
        }
        String reservationId = saleId + ":" + user.id();
        try {
            kafka.send("flash-order-requests", String.valueOf(saleId),
                       new CreateFlashOrder(reservationId, saleId, user.id(), Instant.now()))
                 .get(500, TimeUnit.MILLISECONDS);                   // chờ ack: không để suất rò
        } catch (Exception e) {
            redis.execute(release, keys, String.valueOf(user.id()));
            return ResponseEntity.status(503).body(ReservationResponse.retryLater());
        }
        return ResponseEntity.accepted().body(ReservationResponse.pending(reservationId));
    }
}
```

Các điểm quyết định:

1. **Chờ ack đồng bộ** chỉ áp dụng cho request đã giữ được suất (khoảng 50.000 trong cả sự kiện), không cho 300.000 request mỗi giây; thời gian chờ thêm vài mili-giây không đáng kể.
2. **Producer Kafka cấu hình `acks=all` và idempotent** (mặc định từ Kafka 3.0), để message đã được ack không mất khi broker chính chết.
3. **`InterruptedException`** trong thực tế cần khôi phục cờ ngắt; rút gọn ở đây để tập trung vào luồng.
4. **Trả `202` và đường dẫn theo dõi**: ứng dụng hỏi trạng thái mỗi 1–2 giây hoặc nhận thông báo đẩy khi đơn được tạo.

### 4.4 Consumer tạo đơn

```java
@Component
public class FlashOrderConsumer {
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;

    @KafkaListener(topics = "flash-order-requests", concurrency = "12")
    @Transactional
    public void on(CreateFlashOrder cmd) {
        int inserted = jdbc.update("""
                INSERT INTO flash_reservations(id, sale_id, user_id, status, expires_at)
                VALUES (?, ?, ?, 'PENDING_PAYMENT', now() + interval '10 minutes')
                ON CONFLICT (id) DO NOTHING
                """, cmd.reservationId(), cmd.saleId(), cmd.userId());
        if (inserted == 0) {
            return;                                              // message trùng: đã xử lý
        }
        int ok = jdbc.update("""
                UPDATE flash_sale_items SET reserved = reserved + 1
                WHERE sale_id = ? AND reserved < total
                """, cmd.saleId());
        if (ok == 0) {
            jdbc.update("UPDATE flash_reservations SET status = 'REJECTED' WHERE id = ?", cmd.reservationId());
            redis.opsForValue().set("fs:{sale" + cmd.saleId() + "}:stock", "0");   // Redis đang lạc quan quá
            return;
        }
        jdbc.update("""
                INSERT INTO orders(id, user_id, status, total, created_at)
                SELECT ?, ?, 'PENDING_PAYMENT', price, now() FROM flash_sale_items WHERE sale_id = ?
                """, cmd.reservationId(), cmd.userId(), cmd.saleId());
        // ghi outbox OrderCreated trong cùng transaction: thông báo khách, tạo yêu cầu thanh toán
    }
}
```

Các điểm quyết định:

1. **Ba câu lệnh cùng một transaction**: bản ghi giữ chỗ, trừ tồn kho có điều kiện, tạo đơn; lỗi giữa chừng thì rollback cả ba và Kafka giao lại message.
2. **`concurrency = "12"`** với topic 12 partition: 12 luồng xử lý 12 nhóm sale song song, mỗi sale tuần tự trong partition của nó.
3. **Thông báo cho khách qua outbox** (bài [Saga và outbox](system-design-saga-outbox)), không gọi trực tiếp trong transaction.
4. **Đặt `stock = 0` trên Redis** khi database báo hết là ghi ngoài transaction: nếu transaction rollback sau đó, Redis báo hết sớm một chút; job đối soát (mục 4.6) sẽ sửa lại.

### 4.5 Giải phóng suất khi khách không thanh toán kịp

Job quét chạy mỗi 10 giây trên mọi instance; `SKIP LOCKED` để các instance chia việc mà không chặn nhau:

```sql
WITH expired AS (
    SELECT id FROM flash_reservations
    WHERE status = 'PENDING_PAYMENT' AND expires_at < now()
    ORDER BY expires_at
    LIMIT 200
    FOR UPDATE SKIP LOCKED
)
UPDATE flash_reservations r
SET status = 'EXPIRED'
FROM expired
WHERE r.id = expired.id
RETURNING r.id, r.sale_id, r.user_id;
```

Cùng transaction đó giảm `reserved` của từng sale theo số giữ chỗ vừa hết hạn và huỷ đơn tương ứng; sau khi commit, gọi `release.lua` cho từng khách:

```flow
title: Khách không thanh toán kịp: giải phóng suất và xử lý thanh toán tới muộn
actors: ReservationSweeper, PostgreSQL, Redis, PaymentService
note: Khách A giữ suất lúc 20:00:03, hạn thanh toán 20:10:03
ReservationSweeper -> PostgreSQL: 20:10:10 chọn giữ chỗ quá hạn FOR UPDATE SKIP LOCKED | Mỗi lần tối đa 200 bản ghi, nhiều instance chạy song song không trùng nhau.
PostgreSQL --> ReservationSweeper: giữ chỗ của A: EXPIRED, reserved giảm 1, đơn bị huỷ | Ba thay đổi trong một transaction.
ReservationSweeper -> Redis: release.lua: SREM buyers A, INCR stock | Chạy sau commit; lỗi thì đối soát sẽ trả suất sau.
Redis --> ReservationSweeper: 1: suất trở lại kho
note Redis: cờ "hết hàng" cục bộ hết hạn sau 2 giây, khách B bấm lại và giữ được suất này
PaymentService -> PostgreSQL: 20:10:12 callback thanh toán của A: UPDATE ... SET status = 'PAID' WHERE status = 'PENDING_PAYMENT' | 0 dòng: giữ chỗ đã hết hạn trước đó.
PaymentService -> PaymentService: hoàn tiền tự động cho A, idempotent theo mã giao dịch | Thông báo A: thanh toán quá hạn, tiền đã được hoàn.
```

Ba chi tiết giảm số ca thanh toán tới muộn:

1. **Yêu cầu thanh toán hết hạn sớm hơn giữ chỗ** (9 phút so với 10 phút): cổng thanh toán từ chối giao dịch mới sau 9 phút, nên khoảng chồng lấn chỉ còn các giao dịch đang xử lý dở.
2. **Gia hạn khi thanh toán đang xử lý**: khi khách đã bắt đầu thanh toán, đánh dấu `PAYING` (một trạng thái trung gian) và job quét bỏ qua trạng thái này trong một thời gian giới hạn.
3. **Hoàn tiền tự động và thông báo rõ ràng**: số ca còn lại hiếm, nhưng phải xử lý đúng, không cần người can thiệp.

### 4.6 Đối soát trong và sau sự kiện

Job đối soát chạy mỗi 30 giây trong lúc sale diễn ra và một lần sau khi kết thúc:

1. **Redis theo database**: `stock` trên Redis phải bằng `total − reserved` trong `flash_sale_items` (sai lệch nhỏ trong lúc message đang trên đường là bình thường; sai lệch kéo dài là suất bị rò hoặc Redis lạc quan). Nếu lệch quá ngưỡng trong 2 lần liên tiếp, đặt lại Redis theo database.
2. **Giữ chỗ theo đơn**: mỗi giữ chỗ `PAID` có đúng một đơn đã thanh toán; mỗi `EXPIRED` có đơn bị huỷ.
3. **Thanh toán theo đơn**: mọi giao dịch thành công thuộc về một đơn `PAID` hoặc đã được hoàn.
4. **Tổng kết**: `count(PAID) ≤ total` cho mọi sale. Đây là chỉ số "không bán vượt" được báo cáo cho kinh doanh.

### 4.7 Kiểm thử "không bán vượt"

"Không bán vượt" là bảo đảm quan trọng nhất, nên ShopNow kiểm thử nó trực tiếp thay vì suy ra từ việc đọc mã:

1. **Test đồng thời với Redis và PostgreSQL thật** (Testcontainers): nạp 100 suất, cho 2.000 người dùng ảo cùng gọi endpoint giữ chỗ từ 64 luồng, chạy consumer tới khi hết message; kiểm tra số giữ chỗ `PENDING_PAYMENT` đúng bằng 100, mỗi người dùng tối đa một suất, `reserved = 100`, và Redis `stock = 0`.
2. **Test Redis lạc quan**: nạp Redis 120 suất trong khi database chỉ có 100; kiểm tra đúng 100 giữ chỗ thành công, 20 bị `REJECTED`, và không có đơn nào vượt.
3. **Test hết hạn đồng thời với thanh toán**: tạo giữ chỗ hết hạn, chạy song song job quét và callback thanh toán nhiều lần; kiểm tra mỗi giữ chỗ kết thúc ở đúng một trạng thái, và mọi thanh toán thua cuộc đều có lệnh hoàn tiền.
4. **Test message trùng**: gửi mỗi `CreateFlashOrder` hai lần; số giữ chỗ và `reserved` không đổi so với gửi một lần.
5. **Test rò suất**: làm Kafka từ chối gửi ở 10% request; kiểm tra suất được trả về Redis và tổng `stock + reserved` luôn bằng `total` sau khi đối soát.

Bộ test này chạy trong CI cho mọi thay đổi ở các lớp của flash sale, và chạy lại ở quy mô lớn trong lần kiểm thử tải trước sự kiện (mục 7). Một chỉ số phụ cũng được kiểm tra: thời gian từ lúc giữ chỗ tới lúc đơn được tạo ở p99 phải dưới 5 giây khi hàng đợi chịu tải đỉnh, vì khách đang nhìn màn hình "Đang giữ chỗ" trong suốt khoảng đó.

## 5. Bẫy thường gặp và sự cố

### 5.1 Database làm cổng tồn kho

- **Triệu chứng:** đúng giờ mở bán, pool connection cạn, toàn bộ hệ thống trả 503.
- **Nguyên nhân:** mọi request mua đi thẳng tới `UPDATE ... WHERE stock > 0` trên một dòng.
- **Cách sửa:** phễu nhiều lớp; database chỉ nhận yêu cầu đã giữ được suất, qua hàng đợi.

### 5.2 Đọc rồi ghi tồn kho ở ứng dụng

- **Triệu chứng:** bán vượt vài phần trăm dưới tải cao.
- **Nguyên nhân:** `GET stock` rồi `SET stock - 1` từ nhiều node.
- **Cách sửa:** script Lua nguyên tử trên Redis và cập nhật có điều kiện trong database.

### 5.3 Không cache trạng thái "hết hàng"

- **Triệu chứng:** sau khi deal hết, Redis vẫn nhận 150.000 lần gọi mỗi giây; shard nóng làm chậm các deal khác cùng shard.
- **Cách sửa:** cờ cục bộ có thời hạn ngắn; trang sale tự chuyển sang "đã hết" theo cập nhật định kỳ.

### 5.4 Suất bị giữ mãi

- **Triệu chứng:** sale kết thúc với hàng chưa bán dù nhiều người đang chờ.
- **Nguyên nhân:** không có hạn thanh toán, hoặc giải phóng trong database nhưng quên Redis.
- **Cách sửa:** giữ chỗ có hạn, job quét, `release.lua` idempotent, đối soát.

### 5.5 Báo "mua thành công" quá sớm

- **Triệu chứng:** khách nhận thông báo thành công rồi sau đó bị huỷ; khiếu nại tăng.
- **Nguyên nhân:** coi kết quả của Redis là quyết định cuối cùng.
- **Cách sửa:** trả "Đang giữ chỗ"; chỉ báo thành công khi database đã tạo đơn.

:::pitfall Autoscaling theo CPU cho tải dồn vài giây
Autoscaling cần vài phút để nhận ra tải và khởi động instance mới; flash sale kết thúc trong vài giây. Tăng sẵn số instance theo kế hoạch trước giờ mở bán, và thu lại sau khi sự kiện kết thúc.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Phương án cổng tồn kho | Không bán vượt | Chịu tải | Độ phức tạp | Hợp với |
|---|---|---|---|---|
| Database trực tiếp | Có | Thấp: một dòng nóng | Thấp | Sale nhỏ, vài trăm người |
| Database qua hàng đợi (mọi request vào hàng) | Có | Hàng đợi chịu được, nhưng khách chờ lâu mới biết hết | Trung bình | Lưu lượng vừa, chấp nhận trả lời chậm |
| Redis + hàng đợi + database (bài này) | Có, nhờ database | Cao | Cao | Flash sale lớn |
| Cấp trước suất cho từng node | Có, nhờ database | Rất cao | Cao, cần đối soát khi node chết | Lưu lượng vượt sức một shard Redis |

| Thời hạn giữ chỗ | Ngắn (5 phút) | Dài (30 phút) |
|---|---|---|
| Bán thiếu | Ít: suất quay lại nhanh | Nhiều |
| Trải nghiệm khách chậm | Dễ quá hạn, bực bội | Thoải mái |
| Thanh toán tới muộn | Nhiều hơn | Ít hơn |

Không dùng thiết kế này cho khuyến mãi số lượng lớn hoặc không có thời điểm dồn (mục 1.4): chi phí vận hành Redis riêng, hàng đợi, job quét, đối soát không đáng.

## 7. Vận hành production

- **Kiểm thử tải đúng hình dạng**: không phải tải tăng dần mà là từ gần 0 lên đỉnh trong 1 giây, với phân bố tập trung vào vài deal; chạy trên môi trường giống production ít nhất hai lần trước sự kiện.
- **Diễn tập sự cố (game day)**: tắt bản chính Redis, dừng consumer, làm chậm database, trong lúc chạy tải; kiểm tra phễu tự bảo vệ như mục 3.6.
- **Công tắc khẩn cấp** cho từng deal và cho cả sự kiện: tạm dừng, tiếp tục, đổi hạn mức rate limiter, không cần deploy.
- **Cô lập tài nguyên**: Redis riêng cho flash sale, topic và consumer riêng, connection pool riêng cho consumer tạo đơn, để sự cố của sale không lan sang luồng đặt hàng thường (bulkhead, bài [Resilience](system-design-resilience)).
- **Dashboard sự kiện**: lưu lượng từng lớp phễu, số suất còn theo Redis và theo database, độ trễ hàng đợi (consumer lag), tỉ lệ `REJECTED`, số giữ chỗ hết hạn, số hoàn tiền.
- **Truyền thông**: trang sale hiển thị trạng thái rõ ràng ("đang giữ chỗ", "đã hết", "còn suất do có người không thanh toán"); đội chăm sóc khách hàng có kịch bản trả lời.
- **Sau sự kiện**: đối soát cuối, báo cáo không bán vượt, postmortem với số liệu từng lớp để định cỡ cho lần sau.

## 8. Góc phỏng vấn

:::interview "Thiết kế hệ thống flash sale bán 1.000 sản phẩm cho 1 triệu người mà không bán vượt."
Phễu nhiều lớp: trang tĩnh trên CDN, rate limiter theo người dùng, cờ "hết hàng" cục bộ, cổng tồn kho trên Redis bằng script Lua nguyên tử (kiểm tra khách chưa mua, còn suất, trừ và ghi nhận), hàng đợi tạo đơn theo khoá `sale_id`, consumer idempotent với cập nhật có điều kiện `reserved < total` làm bảo đảm cuối cùng. Trả "Đang giữ chỗ" tới khi database xác nhận. Giữ chỗ có hạn 10 phút, job quét giải phóng suất ở cả database và Redis; đối soát định kỳ.
:::

:::interview "Hàng chục nghìn request mỗi giây vào cùng một sản phẩm: xử lý thế nào ở cache và database?"
Ở cache: cờ "hết hàng" cục bộ có thời hạn ngắn để từ chối không cần mạng; chia tồn kho thành nhiều khoá con ở các shard khác nhau; hoặc cấp trước suất cho từng node. Ở database: không để request của khách chạm tới; chỉ yêu cầu đã giữ suất đi qua hàng đợi theo khoá sản phẩm, xử lý tuần tự bằng transaction ngắn, nên dòng nóng không bị tranh khoá.
:::

:::interview "Giữ chỗ tồn kho có thời hạn khi khách chưa thanh toán: thiết kế thế nào để không giữ mãi và không bán vượt?"
Giữ chỗ là bản ghi có `expires_at` và máy trạng thái PENDING_PAYMENT → PAID, EXPIRED; mọi chuyển trạng thái là cập nhật có điều kiện nên chỉ một bên thắng. Job quét với `FOR UPDATE SKIP LOCKED` chuyển giữ chỗ quá hạn sang EXPIRED, giảm `reserved`, rồi trả suất về Redis bằng script idempotent. Thanh toán tới sau khi hết hạn thì hoàn tiền tự động; yêu cầu thanh toán hết hạn sớm hơn giữ chỗ để giảm chồng lấn.
:::

## Key takeaways

- Flash sale là một phễu: từ chối 99,9% request sớm và rẻ, chỉ request có khả năng thành công tới database.
- Redis bằng script Lua là cổng nhanh, quyết định gần đúng; cập nhật có điều kiện trong database là bảo đảm cuối cùng chống bán vượt.
- Hàng đợi tạo đơn theo khoá sản phẩm biến tranh chấp dòng nóng thành xử lý tuần tự, và tách lỗi giữa giữ chỗ và tạo đơn.
- Giữ chỗ có hạn, chuyển trạng thái có điều kiện, giải phóng idempotent ở cả database và Redis; thanh toán muộn thì hoàn tiền.
- Cờ "hết hàng" cục bộ, chia khoá và cấp trước suất xử lý khoá nóng; tăng sẵn instance thay vì chờ autoscaling.
- Đối soát Redis, giữ chỗ, đơn và thanh toán trong và sau sự kiện; diễn tập sự cố trước ngày chạy thật.
