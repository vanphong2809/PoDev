---
id: art-redis-fundamentals
slug: redis-fundamentals
title: "Redis cơ bản: key-value trong bộ nhớ, TTL và những lệnh không được chạy"
summary: "Redis là gì và vì sao nhanh, mô hình client-server và RESP, đặt tên key, TTL và cách key hết hạn bị xoá, Redis so với Memcached và database, giấy phép Redis và Valkey, các sự cố cơ bản như KEYS *."
topic: redis
subtopic: "Nền tảng"
level: basic
readTimeMin: 25
tags: [redis, key-value, ttl, expire, redis-cli, keys, scan]
updatedAt: 2026-11-13
relatedQuestions: [q-redis-07, q-redis-08, q-redis-09]
relatedArticles: [redis-data-structures, spring-data-redis-basics, redis-performance-internals, system-design-caching, redis-persistence, redis-keyspace-notifications, redis-key-design]
---

Gần như mọi hệ thống backend cỡ vừa trở lên đều có Redis: làm cache, lưu session, đếm lượt, giữ chỗ hàng flash sale. Nó dễ bắt đầu tới mức nhiều người dùng Redis nhiều năm mà không biết key hết hạn bị xoá lúc nào, hay vì sao một lệnh `KEYS *` có thể làm cả hệ thống đứng vài giây. Bài này đặt nền: Redis là gì, chạy thế nào, dùng an toàn ra sao, để các bài sau trong chủ đề có chỗ dựa.

## 1. Tổng quan: Redis là gì và tại sao cần

Mục này trả lời ba câu hỏi trước khi đi vào lệnh: ShopNow gặp vấn đề gì, Redis giải quyết nó bằng cách nào, và khi nào Redis không phải câu trả lời.

### 1.1 Vấn đề cần giải quyết

Trang chi tiết sản phẩm của ShopNow mỗi lần mở phải đọc PostgreSQL 6 truy vấn: thông tin sản phẩm, giá, tồn kho, đánh giá trung bình, khuyến mãi, sản phẩm liên quan. Mỗi truy vấn mất 5–20 ms, cả trang mất khoảng 60 ms ở database (số liệu minh hoạ). Ngày thường 300 lượt xem mỗi giây, database chịu được.

Ngày sale, lượt xem tăng lên 6.000 mỗi giây, tức 36.000 truy vấn mỗi giây dồn vào PostgreSQL. CPU database lên 100%, truy vấn đặt hàng (thứ mang lại tiền) phải xếp hàng sau truy vấn xem sản phẩm. Trong khi đó, 95% số lượt xem chỉ đọc lại đúng những dữ liệu vừa đọc cách đây vài giây.

ShopNow còn những nhu cầu database quan hệ làm không khéo: đếm số lần nhập sai OTP trong 5 phút, phiên đăng nhập dùng chung cho 20 instance, xếp hạng sản phẩm bán chạy theo thời gian thực. Ghi dữ liệu ngắn hạn này vào PostgreSQL tốn tải ghi và vacuum cho thứ vài phút sau đã vô nghĩa.

### 1.2 Redis là gì

**Redis** (REmote DIctionary Server) là một kho dữ liệu dạng **key-value** giữ toàn bộ dữ liệu **trong RAM**, chạy như một server riêng mà ứng dụng gọi qua mạng. Mỗi key là một chuỗi, mỗi value có thể là chuỗi, danh sách, tập hợp, bảng băm, tập có thứ tự và vài kiểu khác.

Hình dung Redis như **bảng ghi chú dán tường của văn phòng**: ai cũng xem được, viết xoá rất nhanh, mỗi tờ có thể ghi "bỏ sau 5 phút"; nhưng tường có diện tích giới hạn và mất điện thì những gì chưa chép ra sổ có thể mất. Phép so sánh không nói được rằng Redis vẫn có cơ chế lưu xuống đĩa (bài 2.4).

Vị trí của Redis trong hệ thống ShopNow:

```text
   Trình duyệt / App
          |
          v
   +-------------+      đọc nhanh, dữ liệu tạm      +---------+
   | 20 instance | <------------------------------> |  Redis  |
   | Spring Boot |                                   | (RAM)   |
   +-------------+                                   +---------+
          |
          | nguồn sự thật, giao dịch
          v
   +-------------+
   | PostgreSQL  |
   +-------------+
```

Redis đứng cạnh database, không thay nó. Ứng dụng hỏi Redis trước; không có thì đọc database rồi ghi lại vào Redis cho lần sau.

### 1.3 Dùng để làm gì

- **Cache**: kết quả truy vấn hoặc API chậm (trang sản phẩm, cấu hình, tỉ giá) với thời hạn sống.
- **Session và token**: phiên đăng nhập dùng chung cho nhiều instance; danh sách token bị thu hồi.
- **Bộ đếm và giới hạn**: lượt xem, số lần nhập sai OTP, rate limit theo người dùng.
- **Cấu trúc dữ liệu thời gian thực**: bảng xếp hạng, giỏ hàng, sản phẩm vừa xem, cửa hàng gần nhất.
- **Điều phối giữa các instance**: khoá phân tán, hàng đợi nhẹ, gửi thông báo nội bộ.

Redis có sẵn dưới dạng dịch vụ managed trên AWS (ElastiCache, MemoryDB), Azure và Google Cloud.

### 1.4 Vì sao chọn Redis (và khi nào không)

| Lựa chọn | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Redis | Rất nhanh (dưới 1 ms trong mạng nội bộ), nhiều cấu trúc dữ liệu, TTL, lệnh nguyên tử | Dữ liệu giới hạn bởi RAM, mặc định có thể mất dữ liệu gần nhất khi sập | Cache, session, bộ đếm, dữ liệu tạm dùng chung |
| Memcached | Đơn giản, đa luồng, tốt cho cache chuỗi thuần | Chỉ có key-value chuỗi, không persistence, không replication sẵn | Cache rất lớn, chỉ get/set |
| Cache trong JVM (Caffeine) | Không tốn round trip mạng, nhanh nhất | Mỗi instance một bản riêng, không dùng chung, mất khi restart | Dữ liệu ít đổi, đọc cực nhiều |
| Bảng trong PostgreSQL | Giao dịch, bền vững, truy vấn linh hoạt | Chậm hơn nhiều với ghi tần suất cao, tốn vacuum | Dữ liệu là nguồn sự thật |

Khi nào **không** nên dùng Redis:

- Dữ liệu là **nguồn sự thật** không được mất (đơn hàng, số dư ví): Redis dùng làm bản sao tạm thì được, làm nơi lưu duy nhất thì không, trừ khi bạn hiểu rõ và chấp nhận cấu hình persistence của nó.
- Dữ liệu **lớn hơn RAM** nhiều lần, hoặc cần **truy vấn linh hoạt** (lọc theo nhiều cột, JOIN, báo cáo): dùng database.
- Hệ thống nhỏ, một instance, dữ liệu ít đổi: cache trong JVM đơn giản hơn và không thêm một thành phần phải vận hành.

### 1.5 Bài viết này đi qua những gì

- Thuật ngữ nền: key, value, TTL, RESP, event loop.
- Cơ chế: một lệnh đi từ ứng dụng tới Redis và quay lại; TTL và hai cách xoá key hết hạn; vì sao `KEYS` nguy hiểm và `SCAN` an toàn hơn.
- Thực hành với `redis-cli` và Docker: đặt tên key, TTL, đếm, tìm key an toàn.
- Năm sự cố cơ bản hay gặp trên production và cách phòng.

Đọc xong, bạn chạy được Redis, dùng `redis-cli` để kiểm tra dữ liệu mà không làm hại production, và giải thích được key hết hạn bị xoá lúc nào.

## 2. Khái niệm nền và thuật ngữ

Các thuật ngữ dưới đây xuất hiện xuyên suốt chủ đề Redis.

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Key | Tên duy nhất của một mục dữ liệu, là chuỗi nhị phân an toàn, tối đa 512 MB (nên ngắn) | `product:1001` |
| Value | Dữ liệu gắn với key, có kiểu (string, hash, list...) | `{"name":"Áo thun"}` |
| TTL (time to live) | Thời gian còn lại trước khi key tự hết hạn | 300 giây |
| Expire | Gắn thời hạn cho key; hết hạn thì key coi như không tồn tại | `EXPIRE product:1001 300` |
| RESP | Giao thức văn bản đơn giản client dùng để gửi lệnh và nhận kết quả | `*2\r\n$3\r\nGET\r\n...` |
| Event loop | Vòng lặp một luồng nhận lệnh từ mọi client và thực hiện lần lượt | Mỗi lệnh chạy trọn rồi mới tới lệnh sau |
| Database index | Redis có 16 "database" đánh số 0–15 trong một instance; Cluster chỉ dùng số 0 | `SELECT 1` |
| Keyspace | Tập hợp mọi key trong một database | `DBSIZE` trả số key |
| O(1), O(N) | Độ phức tạp của lệnh: hằng số hay tăng theo số phần tử | `GET` O(1), `KEYS` O(N) |
| `redis-cli` | Công cụ dòng lệnh chính thức để gửi lệnh tới Redis | `redis-cli -h host PING` |

Mô hình tư duy: Redis là **một từ điển khổng lồ trong RAM**, được canh giữ bởi **một người thủ thư duy nhất** xử lý từng yêu cầu một. Vì chỉ có một người, không bao giờ có hai yêu cầu sửa cùng một mục cùng lúc (mỗi lệnh là nguyên tử). Nhưng cũng vì chỉ có một người, một yêu cầu tốn thời gian ("đọc cho tôi mọi mục bắt đầu bằng chữ p") làm tất cả những người khác phải đứng chờ.

## 3. Cơ chế hoạt động

Mục này đi theo một lệnh từ ứng dụng tới Redis, rồi giải thích hai cơ chế mà người mới hay hiểu sai: TTL được thực thi thế nào, và vì sao lệnh duyệt toàn bộ key nguy hiểm.

### 3.1 Một lệnh đi từ ứng dụng tới Redis và quay lại

Các bước khi service sản phẩm của ShopNow chạy `GET product:1001`:

1. Ứng dụng giữ sẵn một **kết nối TCP** tới Redis (cổng 6379); mở kết nối mới cho mỗi lệnh tốn hơn chính lệnh.
2. Client mã hoá lệnh theo **RESP**: mảng gồm `GET` và `product:1001`, mỗi phần có độ dài phía trước.
3. Redis dùng **I/O multiplexing** (epoll trên Linux) để biết kết nối nào có dữ liệu; event loop đọc byte, ghép thành lệnh.
4. Event loop tra bảng băm chính bằng key (O(1)), kiểm tra hết hạn (mục 3.2), lấy value.
5. Kết quả vào **output buffer** của client rồi được gửi về; client giải mã và trả cho code.

Sơ đồ dưới cho thấy hai client gửi lệnh gần như cùng lúc. Để ý Redis không xử lý song song: lệnh của client B chờ lệnh của client A chạy xong.

```flow
title: Hai client cùng gửi lệnh, event loop xử lý lần lượt
actors: Service sản phẩm, Event loop Redis, Bảng băm trong RAM, Service giỏ hàng
Service sản phẩm -> Event loop Redis: GET product:1001 (RESP) | Gửi qua kết nối TCP có sẵn.
Service giỏ hàng -> Event loop Redis: HINCRBY cart:42 sku-7 1 | Tới gần như cùng lúc; được đọc vào buffer và xếp sau.
Event loop Redis -> Bảng băm trong RAM: tra product:1001, kiểm tra hết hạn | O(1); key còn hạn.
Bảng băm trong RAM --> Event loop Redis: value (chuỗi JSON 2 KB)
Event loop Redis --> Service sản phẩm: trả value | Ghi vào output buffer rồi gửi đi.
Event loop Redis -> Bảng băm trong RAM: HINCRBY cart:42 sku-7 | Chỉ bắt đầu khi lệnh trước xong hẳn.
Event loop Redis --> Service giỏ hàng: (integer) 3
note: Mỗi lệnh chạy trọn vẹn rồi mới tới lệnh sau, nên từng lệnh là nguyên tử
```

Một lệnh đơn giản chạy trong Redis chỉ vài micro giây; phần lớn độ trễ đo ở ứng dụng (0,2–1 ms trong cùng data center, số liệu minh hoạ) là **round trip mạng**.

**Hệ quả thực tế:** mỗi lệnh Redis là nguyên tử, nên `INCR` từ 20 instance cùng lúc vẫn đếm đúng mà không cần khoá. Nhưng "đọc rồi ghi" bằng hai lệnh (`GET` rồi `SET`) thì không nguyên tử; giữa hai lệnh, client khác có thể chen vào.

### 3.2 TTL: key hết hạn bị xoá lúc nào

Thời hạn đặt bằng `EXPIRE key giây` hoặc ngay khi ghi `SET key value EX 300`. Redis lưu **thời điểm hết hạn tuyệt đối** trong một bảng băm riêng. `TTL key` trả số giây còn lại: `-1` là không có thời hạn, `-2` là key không tồn tại.

Redis **không** có bộ hẹn giờ cho từng key. Nó kết hợp hai cách:

1. **Xoá thụ động (lazy expiration):** lệnh chạm vào key thì Redis kiểm tra; quá hạn thì xoá ngay và coi như key không tồn tại.
2. **Xoá chủ động (active expiration):** theo tài liệu Redis, khoảng 10 lần mỗi giây (`hz` mặc định 10), Redis lấy ngẫu nhiên 20 key có TTL, xoá key đã hết hạn, và lặp lại nếu hơn 25% mẫu đã hết hạn (rút gọn; Redis 6+ có thêm `active-expire-effort`).

Sơ đồ dưới mô tả một mã OTP hết hạn và hai con đường để nó bị xoá:

```flow
title: Key OTP hết hạn bị xoá theo hai con đường
actors: Service OTP, Redis, Chu kỳ xoá nền
Service OTP -> Redis: SET otp:0901234567 482913 EX 300 | Mã sống 5 phút.
note Redis: 5 phút trôi qua, key đã quá hạn nhưng vẫn nằm trong RAM
Chu kỳ xoá nền -> Redis: lấy mẫu 20 key có TTL | Nếu otp:0901234567 lọt vào mẫu thì bị xoá ngay.
Service OTP -> Redis: GET otp:0901234567 | Nếu chưa bị chu kỳ nền xoá.
Redis -> Redis: thấy đã quá hạn, xoá key (lazy) | Kiểm tra khi có lệnh chạm vào.
Redis --> Service OTP: (nil) | Với client, key hết hạn luôn giống như không tồn tại.
note: Key hết hạn không bao giờ được trả về, nhưng có thể chiếm RAM một thời gian sau khi hết hạn
```

Hệ quả: client không bao giờ đọc được key quá hạn, nhưng RAM được giải phóng dần chứ không tức thì, và sự kiện `expired` (keyspace notification) phát ra lúc key thực sự bị xoá, có thể trễ hơn thời điểm hết hạn. Trên replica, key hết hạn bị xoá khi master gửi `DEL` sang; trong lúc chờ, replica vẫn trả "không tồn tại".

Ghi đè bằng `SET` không kèm `EX` **xoá thời hạn cũ** (key thành vĩnh viễn), trừ khi dùng `KEEPTTL` (Redis 6.0+). Các lệnh sửa tại chỗ như `INCR`, `HSET`, `LPUSH` giữ nguyên TTL.

**Hệ quả thực tế:** đừng dùng TTL như bộ hẹn giờ chính xác cho nghiệp vụ ("đúng 15 phút thì huỷ đơn"); thời điểm xoá và thời điểm phát sự kiện có thể trễ. Và mỗi lần ghi đè một key cache, nhớ đặt lại `EX`, nếu không key sẽ sống mãi.

### 3.3 Vì sao `KEYS *` nguy hiểm và `SCAN` khác ở đâu

`KEYS pattern` duyệt **toàn bộ** keyspace rồi trả về một lần: O(N) theo tổng số key, không phải số key khớp. Với 20 triệu key, lệnh có thể chạy vài giây (số liệu minh hoạ), và **mọi** client khác phải chờ: API timeout, health check thất bại, Sentinel có thể tưởng master đã chết.

`SCAN cursor MATCH pattern COUNT n` chia việc duyệt thành nhiều lệnh nhỏ:

1. Client gửi `SCAN 0 MATCH product:* COUNT 1000`.
2. Redis duyệt một phần bảng băm (khoảng số bucket ứng với `COUNT`, đây chỉ là gợi ý), trả về **cursor mới** và các key khớp tìm thấy trong phần đó (có thể rỗng).
3. Client gửi lại `SCAN <cursor mới> ...`, lặp tới khi cursor trả về là `0`.
4. Giữa các lần gọi, Redis phục vụ các client khác bình thường.

Đổi lại, một key có thể được trả về **nhiều lần**, và key thêm hoặc xoá trong lúc duyệt có thể có hoặc không xuất hiện. Lệnh tương tự cho từng cấu trúc: `HSCAN`, `SSCAN`, `ZSCAN`.

**Hệ quả thực tế:** trên production, mọi tác vụ "tìm các key theo mẫu" (dọn cache, đếm, xuất dữ liệu) phải dùng `SCAN` theo lô và tốt nhất chạy trên replica. Tốt hơn nữa là thiết kế để không cần tìm: giữ danh sách key liên quan trong một Set, hoặc đặt TTL để chúng tự biến mất.

### 3.4 Dữ liệu nằm trong RAM: điều đó kéo theo gì

1. **Dung lượng:** dữ liệu cộng chi phí quản lý (vài chục byte mỗi key) phải vừa RAM. Mặc định `maxmemory 0` (không giới hạn trên hệ 64-bit) và `noeviction`: không cấu hình thì Redis có thể ăn hết RAM của máy.
2. **Bền vững:** tắt process là mất dữ liệu trong RAM; RDB và AOF (bài 2.4) giảm rủi ro nhưng vẫn có thể mất dữ liệu gần nhất.
3. **Khởi động lại:** nạp hàng chục GB từ đĩa mất vài phút, trong lúc đó Redis trả lỗi `LOADING`.

Về phiên bản: Redis 7.4 (2024) đổi giấy phép sang RSALv2/SSPLv1, Linux Foundation tạo nhánh mã nguồn mở **Valkey** từ 7.2.4; Redis 8.0 thêm lựa chọn AGPLv3 và gộp JSON, tìm kiếm, Bloom filter vào bản Open Source. Lệnh trong chủ đề này áp dụng cho Redis 7.x và Valkey.

**Hệ quả thực tế:** trước khi đưa dữ liệu vào Redis, hỏi: "Redis mất hết dữ liệu này ngay bây giờ thì sao?" và "Một năm nữa nó lớn tới đâu?". Câu trả lời quyết định TTL, `maxmemory-policy` và có cần persistence hay không.

## 4. Sử dụng trong thực tế

Mục này dựng một Redis cục bộ, rồi đi qua các thao tác hằng ngày của đội ShopNow: đặt tên key, cache có TTL, đếm, tìm key an toàn và đọc thông tin server.

### 4.1 Chạy Redis bằng Docker và kết nối bằng `redis-cli`

Lệnh dưới chạy Redis 7.4 với giới hạn bộ nhớ và chính sách xoá phù hợp cho cache. Để ý hai tham số `--maxmemory` và `--maxmemory-policy`: thiếu chúng, Redis dùng mặc định không giới hạn và `noeviction`.

```bash
docker run -d --name shopnow-redis -p 6379:6379 redis:7.4-alpine \
  redis-server --maxmemory 256mb --maxmemory-policy allkeys-lru \
               --requirepass dev-only-password

# Kết nối và kiểm tra
docker exec -it shopnow-redis redis-cli -a dev-only-password
127.0.0.1:6379> PING
PONG
127.0.0.1:6379> CONFIG GET maxmemory-policy
1) "maxmemory-policy"
2) "allkeys-lru"
```

`PING` trả `PONG` nghĩa là kết nối và xác thực thành công. Trên máy dev, đặt mật khẩu ngay từ đầu giúp bạn quen với việc Redis production luôn cần xác thực (bài vận hành 4.2 nói về ACL và TLS). Tham số `-a` làm lộ mật khẩu trong lịch sử shell; khi làm việc với server thật, dùng biến môi trường `REDISCLI_AUTH` thay thế.

### 4.2 Quy ước đặt tên key

Redis không có bảng hay schema, nên quy ước tên key là thứ duy nhất giữ cho dữ liệu có trật tự. ShopNow dùng dạng `<service>:<loại>:<id>[:<phần>]`, phân tách bằng dấu hai chấm:

```text
catalog:product:1001            chi tiết sản phẩm (cache, TTL 10 phút)
catalog:product:1001:reviews    thống kê đánh giá (cache, TTL 30 phút)
auth:otp:0901234567             mã OTP (TTL 5 phút)
auth:otp-attempts:0901234567    số lần nhập sai (TTL 5 phút)
cart:user:42                    giỏ hàng (Hash, TTL 30 ngày)
stats:views:product:1001        bộ đếm lượt xem (không TTL, gộp ghi mỗi phút)
```

Các điểm quyết định trong quy ước:

- **Tiền tố service** (`catalog`, `auth`, `cart`): khi nhiều service dùng chung một Redis, nhìn key biết ngay ai sở hữu, tránh hai đội cùng dùng `product:1001` với hai định dạng khác nhau.
- **Key ngắn nhưng đọc được:** mỗi byte của key nhân với hàng chục triệu key là RAM thật. `catalog:product:1001` tốt hơn `shopnow_catalog_service_product_detail_1001`, nhưng không cần rút gọn tới mức `c:p:1001` khó hiểu.
- **Không nhúng dữ liệu nhạy cảm** (email, số thẻ) vào key: key xuất hiện trong log, `MONITOR`, công cụ phân tích bộ nhớ.
- **Ghi quy ước vào tài liệu** cùng TTL mặc định của mỗi loại key: đó là "schema" của Redis.

### 4.3 Cache có TTL và bộ đếm

Phiên `redis-cli` dưới mô phỏng cache trang sản phẩm và bộ đếm OTP. Để ý cách `SET ... EX` đặt giá trị và thời hạn trong **một** lệnh, và cách `SET` thường xoá mất TTL.

```bash
127.0.0.1:6379> SET catalog:product:1001 '{"id":1001,"name":"Ao thun","price":199000}' EX 600
OK
127.0.0.1:6379> TTL catalog:product:1001
(integer) 600
127.0.0.1:6379> SET catalog:product:1001 '{"id":1001,"name":"Ao thun","price":179000}'
OK
127.0.0.1:6379> TTL catalog:product:1001
(integer) -1          # ghi đè không kèm EX: key thành vĩnh viễn
127.0.0.1:6379> SET catalog:product:1001 '{"id":1001,"price":179000}' EX 600
OK
127.0.0.1:6379> INCR auth:otp-attempts:0901234567
(integer) 1
127.0.0.1:6379> EXPIRE auth:otp-attempts:0901234567 300 NX
(integer) 1           # NX (Redis 7.0+): chỉ đặt TTL nếu key chưa có TTL
127.0.0.1:6379> INCR auth:otp-attempts:0901234567
(integer) 2
127.0.0.1:6379> TTL auth:otp-attempts:0901234567
(integer) 297         # INCR giữ nguyên TTL
```

Giải thích từng điểm quyết định:

- `EX 600` cho trang sản phẩm: 10 phút là mức ShopNow chấp nhận giá hiển thị cũ (khi đổi giá, service catalog chủ động xoá key; TTL chỉ là lưới an toàn).
- Ghi đè không `EX` biến cache thành dữ liệu vĩnh viễn; nếu lỗi này nằm trong code, bộ nhớ Redis tăng dần không giới hạn (sự cố 5.2).
- `INCR` rồi `EXPIRE ... NX`: bộ đếm sống 5 phút tính từ lần sai đầu tiên. Không có `NX`, mỗi lần sai lại kéo dài thời hạn, kẻ tấn công thử chậm vẫn bị khoá mãi (có thể là điều bạn muốn, nhưng phải chọn có chủ đích). Trên Redis cũ hơn 7.0, dùng `TTL` để kiểm tra hoặc gộp hai lệnh bằng Lua (bài 2.3).
- Hai lệnh `INCR` và `EXPIRE` vẫn là hai round trip: nếu ứng dụng chết giữa chừng, key có thể không có TTL. Bài nguyên tử (2.3) chỉ cách gộp an toàn.

### 4.4 Tìm và dọn key an toàn

Đội catalog cần xoá toàn bộ cache sản phẩm của một danh mục sau khi đổi cấu trúc JSON. Cách sai là `redis-cli KEYS 'catalog:product:*' | xargs redis-cli DEL`. Cách đúng dùng `--scan` của `redis-cli` (gọi `SCAN` lặp bên dưới) và `UNLINK` (xoá ở luồng nền, bài 2.1):

```bash
# Đếm trước khi xoá, chạy trên replica nếu có thể
redis-cli -h redis-replica.shopnow.internal --scan \
  --pattern 'catalog:product:*' --count 1000 | wc -l

# Xoá theo lô 500 key mỗi lệnh trên master
redis-cli -h redis-master.shopnow.internal --scan \
  --pattern 'catalog:product:*' --count 1000 \
  | xargs -n 500 redis-cli -h redis-master.shopnow.internal UNLINK
```

Vì sao từng lựa chọn: `--count 1000` làm mỗi lần `SCAN` duyệt vừa đủ để nhanh mà không chặn lâu; `xargs -n 500` giới hạn mỗi lệnh `UNLINK` ở 500 key thay vì một lệnh khổng lồ; đếm trên replica tránh thêm tải cho master. Cách kiểm chứng: theo dõi `redis-cli --latency` ở một cửa sổ khác trong lúc chạy, độ trễ phải giữ ở mức dưới 1–2 ms.

Một cách dọn tốt hơn nữa không cần quét: **đổi phiên bản trong tên key**. Khi đổi cấu trúc JSON, code mới đọc ghi `catalog:v2:product:1001`; key `v1` không ai đọc nữa và tự biến mất theo TTL.

### 4.5 Đọc thông tin server bằng `INFO`

`INFO` là lệnh đầu tiên khi có sự cố. Lệnh dưới lấy vài chỉ số quan trọng nhất:

```bash
redis-cli INFO server   | grep -E 'redis_version|uptime_in_days'
redis-cli INFO memory   | grep -E '^used_memory_human|maxmemory_human|maxmemory_policy'
redis-cli INFO stats    | grep -E 'keyspace_(hits|misses)|evicted_keys|expired_keys'
redis-cli INFO keyspace
# db0:keys=1824311,expires=1790022,avg_ttl=412337
```

Cách đọc: `keyspace_hits` và `keyspace_misses` cho biết tỉ lệ cache hit; `evicted_keys` tăng nghĩa là Redis đang phải xoá key vì thiếu bộ nhớ; dòng `db0` cho thấy 1,82 triệu key, trong đó 1,79 triệu có TTL. Nếu `expires` thấp hơn `keys` nhiều trong một Redis chỉ dùng làm cache, đó là dấu hiệu code quên đặt TTL. Các chỉ số này là đầu vào của dashboard giám sát (bài 4.2).

### 4.6 Kiểm chứng bằng test

Để chắc quy ước TTL được giữ trong code, ShopNow viết một test tích hợp chạy Redis thật bằng Testcontainers (cấu hình Spring ở bài 1.3) và kiểm tra mọi key cache sau khi gọi service đều có TTL:

```java
@Test
void every_catalog_key_has_ttl() {
    productService.getProduct(1001L);   // gọi qua cache

    try (Cursor<String> keys = redis.scan(
            ScanOptions.scanOptions().match("catalog:*").count(100).build())) {
        keys.forEachRemaining(key ->
            assertThat(redis.getExpire(key)).as("TTL của %s", key).isPositive());
    }
}
```

`redis` ở đây là `StringRedisTemplate`; `getExpire` trả `-1` cho key không có TTL nên assertion bắt được lỗi quên `EX` ngay trong CI, trước khi nó làm đầy bộ nhớ production.

## 5. Bẫy thường gặp và sự cố

Mỗi sự cố dưới đây đi theo trình tự: triệu chứng, nguyên nhân, cách phát hiện, khắc phục ngay, phòng ngừa.

### 5.1 `KEYS *` trong job dọn dẹp làm cả hệ thống timeout

- **Triệu chứng:** đúng 2 giờ sáng mỗi ngày, API của nhiều service cùng báo `RedisCommandTimeoutException` trong 3–5 giây; Sentinel ghi log `+sdown` rồi tự hết.
- **Nguyên nhân:** một job dọn cache chạy `KEYS session:*` trên Redis 25 triệu key. Lệnh chạy hàng giây, event loop bị chặn.
- **Phát hiện:** `SLOWLOG GET 10` thấy `KEYS` với thời gian hàng triệu micro giây; `LATENCY LATEST` có sự kiện `command`.
- **Khắc phục ngay:** tắt job; nếu đang có lệnh chặn thì chỉ chờ, không có cách huỷ lệnh `KEYS` đang chạy.
- **Phòng ngừa:** thay bằng `SCAN` theo lô hoặc TTL; chặn lệnh nguy hiểm cho user ứng dụng bằng ACL (`-keys -flushall -flushdb`); review code tìm `keys(` trong `RedisTemplate`.

### 5.2 Key cache không có TTL làm đầy bộ nhớ

- **Triệu chứng:** bộ nhớ Redis tăng đều vài trăm MB mỗi ngày, tới khi chạm `maxmemory` thì ghi bị lỗi `OOM command not allowed when used memory > 'maxmemory'` (nếu dùng `noeviction`) hoặc các key quan trọng bị xoá (nếu dùng LRU).
- **Nguyên nhân:** code ghi đè cache bằng `SET` không kèm `EX`, hoặc dùng `opsForValue().set(key, value)` không truyền thời hạn.
- **Phát hiện:** `INFO keyspace` thấy `expires` ít hơn `keys` nhiều; `redis-cli --scan` lấy mẫu rồi `TTL` từng key thấy `-1`.
- **Khắc phục ngay:** quét bằng `SCAN` và đặt `EXPIRE` cho key thiếu TTL theo tiền tố; tăng `maxmemory` tạm thời nếu còn RAM.
- **Phòng ngừa:** test như mục 4.6; wrapper chung bắt buộc truyền TTL; `maxmemory` và policy phù hợp luôn được đặt.

### 5.3 Dùng Redis làm nơi lưu duy nhất rồi mất dữ liệu

- **Triệu chứng:** sau khi container Redis được lịch bảo trì khởi động lại, toàn bộ giỏ hàng của khách biến mất; tổng đài nhận khiếu nại.
- **Nguyên nhân:** giỏ hàng chỉ lưu trong Redis, container chạy không có volume và không bật persistence; restart là RAM trống.
- **Phát hiện:** `INFO persistence` thấy `aof_enabled:0` và không có RDB gần đây; `INFO server` thấy `uptime_in_seconds` nhỏ.
- **Khắc phục ngay:** không khôi phục được nếu không có bản sao; thông báo người dùng.
- **Phòng ngừa:** phân loại dữ liệu: cache (mất được) và dữ liệu nghiệp vụ (không được mất). Dữ liệu nghiệp vụ phải có nguồn sự thật ở database hoặc Redis được cấu hình persistence, replication, sao lưu có chủ đích (bài 2.4, 3.1).

### 5.4 Redis lộ ra Internet không có mật khẩu

- **Triệu chứng:** dữ liệu biến mất, xuất hiện key lạ; CPU máy chủ cao bất thường.
- **Nguyên nhân:** Redis chạy trên máy ảo có IP public, cấu hình `bind 0.0.0.0` và tắt `protected-mode` để "cho tiện", không có mật khẩu. Các công cụ quét tự động tìm thấy trong vài giờ và dùng lệnh `CONFIG SET` để ghi file lên đĩa, một kỹ thuật chiếm quyền máy chủ đã được biết tới rộng rãi.
- **Phát hiện:** `CONFIG GET dir` và `CONFIG GET dbfilename` có giá trị lạ; `CLIENT LIST` thấy IP ngoài.
- **Khắc phục ngay:** chặn cổng ở firewall, coi máy chủ là đã bị xâm nhập.
- **Phòng ngừa:** Redis chỉ nằm trong mạng riêng, `protected-mode yes`, bắt buộc xác thực (ACL), tắt các lệnh quản trị cho user ứng dụng (bài 4.2).

## 6. Trade-off, so sánh và khi nào không dùng

Redis đánh đổi độ bền và dung lượng để lấy tốc độ và sự đơn giản (bảng so sánh với Memcached, Caffeine, PostgreSQL ở mục 1.4).

Cây quyết định nhanh:

- **Dùng Redis** khi dữ liệu nhỏ hơn RAM, truy cập rất thường xuyên, dùng chung giữa nhiều instance, và mất đi thì dựng lại được (hoặc có nguồn sự thật ở chỗ khác).
- **Cân nhắc** khi dữ liệu nghiệp vụ chỉ nằm ở Redis: phải có persistence, replication, sao lưu và hiểu rõ khoảng dữ liệu có thể mất.
- **Không dùng** khi cần giao dịch nhiều bảng, truy vấn phức tạp, hoặc khi hệ thống chỉ có một instance và cache trong JVM là đủ.

## 7. Góc phỏng vấn

Câu hỏi nền về Redis thường kiểm tra bạn có hiểu mô hình một luồng và TTL, hay chỉ dùng như một cái map.

:::interview "Redis là gì, vì sao nhanh hơn database? Khi nào không nên dùng Redis?"
Redis là kho key-value giữ dữ liệu trong RAM, chạy như server riêng. Nhanh vì đọc ghi RAM thay vì đĩa, cấu trúc dữ liệu được tối ưu, xử lý lệnh trong một event loop không tốn chi phí khoá và chuyển ngữ cảnh; độ trễ chủ yếu là round trip mạng. Không nên dùng làm nơi lưu duy nhất cho dữ liệu không được mất, cho dữ liệu lớn hơn RAM, hay khi cần truy vấn linh hoạt. Bị trừ điểm: nói "Redis nhanh vì đa luồng" hoặc "Redis không bao giờ mất dữ liệu".
:::

:::interview "TTL hoạt động thế nào? Key hết hạn bị xoá lúc nào?"
Redis lưu thời điểm hết hạn tuyệt đối. Key bị xoá theo hai cách: thụ động khi có lệnh chạm vào và thấy đã quá hạn; chủ động bằng chu kỳ nền khoảng 10 lần mỗi giây lấy mẫu key có TTL và xoá key hết hạn, lặp lại nếu tỉ lệ hết hạn cao. Client không bao giờ đọc được key quá hạn, nhưng RAM có thể chưa được giải phóng ngay. Ghi đè bằng `SET` không `EX` làm mất TTL. Bị trừ điểm: nói mỗi key có một timer riêng.
:::

## Key takeaways

- Redis là kho key-value trong RAM, xử lý lệnh trong một event loop: mỗi lệnh nguyên tử, nhưng một lệnh chậm chặn tất cả.
- Đặt TTL cho mọi key tạm; `SET` không `EX` xoá TTL cũ, `INCR` và `HSET` giữ TTL.
- Key hết hạn bị xoá khi có lệnh chạm vào hoặc bởi chu kỳ lấy mẫu nền; không dùng TTL làm hẹn giờ chính xác.
- Không chạy `KEYS` trên production; dùng `SCAN` theo lô, `UNLINK`, và thiết kế để không phải quét.
- Luôn đặt `maxmemory` và policy, quy ước tên key có tiền tố service, Redis chỉ trong mạng riêng và có xác thực.
