---
id: art-redis-real-world-problems
slug: redis-real-world-problems
title: "Bài toán thực tế với Redis: session, OTP, chống brute force, đếm, hàng đợi hẹn giờ"
summary: "Thiết kế và code cho bài toán Redis hay gặp: session với Spring Session, OTP có hạn và giới hạn thử, chống dò mật khẩu, chống gửi trùng, gộp ghi bộ đếm, hàng đợi hẹn giờ không mất không trùng."
topic: redis
subtopic: "Bài toán thực tế"
level: advanced
readTimeMin: 30
tags: [redis, spring-session, otp, brute-force, idempotency, counter, delayed-queue, sorted-set]
updatedAt: 2026-11-14
relatedQuestions: [q-redis-30, q-redis-31]
relatedArticles: [redis-atomicity-lua, redis-caching-patterns, redis-memory-eviction, redis-data-structures, session-authentication, distributed-rate-limiter, redis-pubsub-streams]
---

Phần lớn câu hỏi "dùng Redis thế nào" trong phỏng vấn Senior không hỏi về lệnh, mà hỏi về một bài toán: làm OTP, chặn đăng nhập sai, đếm lượt xem, huỷ đơn quá hạn. Mỗi bài toán có một thiết kế "trông đúng" nhưng sai ở chỗ đồng thời, chỗ hết hạn, hoặc chỗ Redis mất dữ liệu. Bài này đi qua các bài toán ShopNow gặp hằng ngày, với thiết kế, code chạy được, và những sai lầm đã thực sự xảy ra.

## 1. Tổng quan: bài toán thực tế với Redis là gì và tại sao cần

Mục này liệt kê các bài toán, cấu trúc Redis cho từng bài, và khi nào Redis không phải câu trả lời.

### 1.1 Vấn đề cần giải quyết

Trong một quý, đội backend ShopNow nhận các yêu cầu sau, đều có chữ "dùng Redis" trong ticket:

- 20 instance ứng dụng phía sau load balancer cần dùng chung phiên đăng nhập.
- Đăng nhập bằng số điện thoại với mã OTP 6 số, hết hạn sau 5 phút, sai 5 lần thì khoá.
- Chặn dò mật khẩu: một tài khoản hoặc một IP sai quá nhiều lần thì tạm chặn.
- API thanh toán và API tạo đơn nhận request thử lại từ app di động khi mạng chập chờn, không được tạo hai đơn.
- Đếm lượt xem sản phẩm (hàng nghìn lượt mỗi giây) và lưu về database để báo cáo.
- Huỷ đơn chưa thanh toán sau 15 phút, nhắc giỏ hàng bị bỏ quên sau 2 giờ.

Phiên bản đầu của gần như mỗi tính năng đều có lỗi: OTP bị dò được vì gửi lại mã thì bộ đếm sai bị xoá, đơn bị huỷ hai lần, lượt xem mất khi Redis khởi động lại, kẻ xấu khoá tài khoản của người khác bằng cách cố tình nhập sai.

### 1.2 Bài toán thực tế với Redis là gì

Mỗi bài toán ở đây là sự kết hợp của **một vài khối xây dựng** đã gặp ở các bài trước: key có TTL (bài 1.1), cấu trúc dữ liệu phù hợp (bài 1.2), thao tác nguyên tử bằng Lua (bài 2.3), và một quyết định rõ ràng về **nguồn sự thật** khi Redis mất dữ liệu (bài 2.4, 3.1).

Phép so sánh: Redis là **bảng trắng của phòng điều phối**. Nó tuyệt vời cho thứ thay đổi liên tục và ai cũng cần nhìn (ai đang trực, việc nào sắp tới hạn, đã gọi khách bao nhiêu lần), nhưng hợp đồng đã ký vẫn phải nằm trong tủ hồ sơ (database).

### 1.3 Dùng để làm gì

| Bài toán | Khối xây dựng chính | Nguồn sự thật khi Redis mất |
|---|---|---|
| Session phân tán | Hash + TTL (Spring Session) | Không có: người dùng đăng nhập lại |
| OTP | String + TTL, bộ đếm, Lua | Không cần: người dùng xin mã mới |
| Chống dò mật khẩu | Bộ đếm theo cửa sổ thời gian | Không cần: giới hạn bắt đầu lại |
| Chống gửi trùng | `SET NX` + TTL | Bảng idempotency trong database cho thanh toán |
| Đếm lượt xem | `HINCRBY` + gộp ghi | Database (mất tối đa một chu kỳ gộp) |
| Hàng đợi hẹn giờ | Sorted set + Lua | Database (job quét đối soát) |

### 1.4 Vì sao chọn Redis (và khi nào không)

| Cách | Ưu điểm | Nhược điểm |
|---|---|---|
| Redis | Nhanh, TTL sẵn, thao tác nguyên tử, dùng chung mọi instance | Có thể mất dữ liệu gần nhất; giới hạn RAM |
| Database (bảng + index, `SELECT ... FOR UPDATE SKIP LOCKED`) | Bền, giao dịch cùng dữ liệu nghiệp vụ | Chậm hơn với ghi tần suất cao, tốn vacuum với dữ liệu ngắn hạn |
| Bộ nhớ trong JVM | Nhanh nhất | Không dùng chung giữa instance |

Khi nào **không** dùng Redis: lượng nhỏ (vài chục job mỗi phút) mà database xử lý thoải mái và cần giao dịch cùng nghiệp vụ, ví dụ hàng đợi việc nền bằng bảng `jobs` với `SKIP LOCKED`; hoặc dữ liệu không được mất mà không có nguồn sự thật nào khác.

### 1.5 Bài viết này đi qua những gì

- Cơ chế chung của từng bài toán: session, OTP, chống brute force, gộp ghi, hàng đợi hẹn giờ, chống trùng.
- Code Spring Boot cho từng bài toán, với các điểm quyết định và cách kiểm chứng.
- Sáu sai lầm đã gặp trên production.
- Metric cần theo dõi cho từng loại.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Fixed window counter | Bộ đếm reset theo cửa sổ thời gian cố định nhờ TTL | Sai mật khẩu trong 15 phút |
| Cooldown | Khoảng chờ tối thiểu giữa hai lần làm một việc | Gửi lại OTP sau 60 giây |
| Visibility timeout | Thời hạn một worker giữ việc; quá hạn thì việc được trả lại | 60 giây |
| Gộp ghi (write aggregation) | Đếm trong Redis, định kỳ ghi tổng vào database | Lượt xem mỗi phút |
| Time index | Sorted set với điểm là thời điểm, để lấy phần tử tới hạn | `ZADD jobs <dueAt> job-id` |
| Idempotency key | Khoá do client gửi để request thử lại không bị xử lý hai lần | Header `Idempotency-Key` |
| Spring Session | Thư viện lưu `HttpSession` vào kho ngoài như Redis | `spring-session-data-redis` |
| Nguồn sự thật | Nơi lưu bản đúng cuối cùng khi các bản sao lệch nhau | PostgreSQL |

Mô hình tư duy: với mỗi bài toán, trả lời bốn câu trước khi viết code: **key là gì và hết hạn khi nào**, **thao tác nào phải nguyên tử**, **Redis mất dữ liệu thì sao**, và **kẻ xấu lạm dụng thế nào**.

## 3. Cơ chế hoạt động

Mục này trình bày thiết kế của từng bài toán theo bốn câu hỏi trên.

### 3.1 Session phân tán với Spring Session

Không có session dùng chung, người dùng đăng nhập ở instance A, request sau tới instance B bị coi là chưa đăng nhập. Spring Session thay `HttpSession` của servlet container bằng session lưu ở Redis:

1. Filter `SessionRepositoryFilter` đọc cookie `SESSION`, lấy id.
2. Tải session từ Redis: một hash `spring:session:sessions:<id>` với các field `creationTime`, `lastAccessedTime`, `maxInactiveInterval` và mỗi thuộc tính một field `sessionAttr:<tên>`.
3. Ứng dụng đọc ghi thuộc tính như `HttpSession` bình thường.
4. Cuối request, Spring Session ghi các thay đổi (chế độ `save-mode` mặc định chỉ ghi thuộc tính được `setAttribute`) và cập nhật `lastAccessedTime`, gia hạn TTL bằng `maxInactiveInterval` (mặc định 30 phút).

Spring Session 3 có hai loại repository: `RedisSessionRepository` (mặc định trong Spring Boot 3, đơn giản, chỉ một hash mỗi session) và `RedisIndexedSessionRepository` (thêm index để tìm mọi session của một người dùng và phát sự kiện hết hạn, dựa vào keyspace notification, tạo thêm key phụ). Chỉ dùng loại indexed khi cần các tính năng đó, ví dụ "đăng xuất mọi thiết bị".

Bốn câu hỏi: key `spring:session:sessions:<id>` hết hạn sau 30 phút không hoạt động; nguyên tử không quan trọng (mỗi session thường một người dùng); Redis mất dữ liệu thì người dùng đăng nhập lại, chấp nhận được; lạm dụng: session lưu quá nhiều dữ liệu (cả giỏ hàng, danh sách sản phẩm) làm mỗi request đọc ghi hàng chục KB.

**Hệ quả thực tế:** session chỉ chứa định danh và vài thuộc tính nhỏ; Redis session nằm ở instance riêng với policy phù hợp (bài 3.3).

### 3.2 OTP: mã có hạn, giới hạn thử, giới hạn gửi

OTP cần ba loại key, mỗi loại một vòng đời:

| Key | Giá trị | TTL | Mục đích |
|---|---|---|---|
| `otp:code:{phone}` | Mã 6 số | 5 phút | Mã đang có hiệu lực |
| `otp:attempts:{phone}` | Số lần nhập sai | 15 phút, đặt ở lần sai đầu | Khoá sau 5 lần sai |
| `otp:cooldown:{phone}` | `1` | 60 giây | Không gửi lại quá nhanh |
| `otp:daily:{phone}:{ngày}` | Số mã đã gửi | 1 ngày | Giới hạn chi phí SMS |

Điểm then chốt: **bộ đếm lần sai không bị reset khi gửi lại mã**. Nếu gửi lại mã xoá bộ đếm, kẻ tấn công thử 4 lần, xin mã mới, thử tiếp 4 lần, lặp lại tới khi trúng: với mã 6 số và đủ thời gian, xác suất trúng tăng tuyến tính theo số lần xin mã. Bộ đếm có TTL riêng dài hơn mã.

Xác minh phải nguyên tử: kiểm tra đã bị khoá chưa, so mã, tăng bộ đếm nếu sai, xoá cả mã và bộ đếm nếu đúng. Làm bằng nhiều lệnh riêng cho phép hai request song song cùng thử mã khi bộ đếm đang ở 4, vượt giới hạn 5. Sơ đồ dưới cho thấy luồng xác minh bằng một script:

```flow
title: Xác minh OTP: kiểm tra khoá, so mã, đếm lần sai trong một bước
actors: Người dùng, Service OTP, Redis
Người dùng -> Service OTP: POST /otp/verify 0901234567 mã 111111
Service OTP -> Redis: EVALSHA verify otp:attempts:{0901234567} otp:code:{0901234567} 111111 5 900 | Một script, hai key cùng hash tag.
Redis -> Redis: attempts = 2 < 5; code = 482913 khác 111111; INCR attempts = 3 | Sai: chỉ tăng bộ đếm.
Redis --> Service OTP: 0 (sai, còn 2 lần)
Người dùng -> Service OTP: POST /otp/resend | Xin mã mới.
Service OTP -> Redis: SET otp:cooldown:{0901234567} 1 NX EX 60 rồi SET otp:code:{...} mã mới EX 300 | Không đụng tới bộ đếm lần sai.
Người dùng -> Service OTP: POST /otp/verify mã đúng
Service OTP -> Redis: EVALSHA verify ... | attempts = 3 < 5, mã khớp.
Redis -> Redis: DEL code và attempts | Mã chỉ dùng được một lần.
Redis --> Service OTP: 1 (thành công)
```

Bốn câu hỏi: TTL như bảng trên; xác minh nguyên tử bằng Lua; Redis mất dữ liệu thì mã cũ mất, người dùng xin mã mới (và bộ đếm cũng mất, chấp nhận vì failover hiếm); lạm dụng: dò mã (bộ đếm không reset), gửi SMS hàng loạt tốn tiền (cooldown, giới hạn theo ngày, theo IP, CAPTCHA).

**Hệ quả thực tế:** viết bảng vòng đời key trước khi viết code; mọi lỗ hổng OTP từng gặp đều đến từ một key có vòng đời sai.

### 3.3 Chống dò mật khẩu

Bộ đếm cửa sổ cố định: `INCR auth:fail:user:<id>` với TTL 15 phút đặt ở lần sai đầu; vượt 10 thì tạm chặn. Cần hai chiều:

- **Theo tài khoản:** chặn dò một tài khoản từ nhiều IP.
- **Theo IP (hoặc thiết bị):** chặn một IP thử nhiều tài khoản (credential stuffing).

Cạm bẫy của khoá theo tài khoản là **tấn công từ chối dịch vụ nhắm vào người dùng**: kẻ xấu cố tình nhập sai 10 lần cho tài khoản của nạn nhân, khoá họ ngoài. Biện pháp: khi vượt ngưỡng tài khoản, yêu cầu thêm bước (CAPTCHA, OTP qua email) thay vì khoá cứng; đếm riêng theo cặp (tài khoản, thiết bị đã tin cậy) để người dùng thật đăng nhập từ thiết bị quen vẫn được.

Cửa sổ cố định cho phép dồn lần thử ở ranh giới cửa sổ (10 lần cuối cửa sổ này, 10 lần đầu cửa sổ sau). Với chống brute force, mức sai lệch đó chấp nhận được; cần chính xác hơn thì dùng cửa sổ trượt hoặc token bucket (`distributed-rate-limiter`).

**Hệ quả thực tế:** đếm theo nhiều chiều, phản ứng theo bậc (chậm lại, CAPTCHA, chặn tạm), và không để ngưỡng tài khoản trở thành công cụ khoá người khác.

### 3.4 Gộp ghi bộ đếm về database

Ghi `UPDATE product SET views = views + 1` cho mỗi lượt xem là 5.000 lệnh cập nhật mỗi giây vào vài hàng nóng, gây tranh chấp khoá hàng và WAL lớn. Gộp ghi:

1. Mỗi lượt xem: `HINCRBY stats:views:{pending} <productId> 1`, O(1).
2. Mỗi phút, job đổi tên hash bằng `RENAME stats:views:{pending} stats:views:{flushing}:<thời điểm>` (nguyên tử: lượt xem mới đi vào hash `pending` mới, không xen vào lô đang gộp).
3. Đọc hash `flushing` (vài nghìn field), ghi một lệnh `UPDATE ... FROM (VALUES ...)` hoặc batch vào database.
4. Ghi xong thì xoá hash `flushing`.

Hai điểm lỗi cần quyết định:

- **Job chết sau bước 2, trước bước 4:** hash `flushing` còn lại; job lần sau xử lý các hash `flushing` cũ trước.
- **Database đã ghi nhưng xoá hash thất bại:** lần sau ghi lại, đếm hai lần. Chặn bằng cách lưu id lô (tên hash) vào bảng `processed_batches` trong **cùng transaction** với `UPDATE`; lô đã có id thì chỉ xoá hash.

Bốn câu hỏi: key `{pending}` không TTL (luôn được đổi tên mỗi phút); `HINCRBY` và `RENAME` đều nguyên tử; Redis mất dữ liệu thì mất tối đa một phút lượt xem (chấp nhận được với thống kê); lạm dụng: bot làm tăng lượt xem (lọc ở tầng ứng dụng, đếm duy nhất bằng HyperLogLog nếu cần).

**Hệ quả thực tế:** Redis làm bộ đệm ghi cho số liệu chịu được mất một chút; số liệu tiền tệ không đi qua đường này.

### 3.5 Hàng đợi hẹn giờ bằng sorted set

Bài toán: huỷ đơn chưa thanh toán sau 15 phút, nhắc giỏ hàng sau 2 giờ. Sorted set với **điểm là thời điểm tới hạn** (mili giây) là chỉ mục thời gian tự nhiên:

1. Lên lịch: `ZADD dq:{orders}:delayed <dueAtMs> <jobId>`, chi tiết job lưu ở hash `dq:{orders}:job:<jobId>`.
2. Worker lấy việc tới hạn bằng một script: lấy tối đa N phần tử có điểm ≤ bây giờ, xoá khỏi `delayed`, thêm vào `dq:{orders}:processing` với điểm là **bây giờ + visibility timeout**. Script bảo đảm hai worker không lấy cùng job.
3. Xử lý xong: `ZREM processing jobId` và xoá hash chi tiết (ack).
4. Job dọn dẹp: phần tử trong `processing` có điểm < bây giờ (worker chết hoặc quá chậm) được trả về `delayed` để chạy lại, tăng số lần thử; quá N lần thì chuyển sang danh sách lỗi.

Sơ đồ dưới đi qua trường hợp worker chết giữa chừng:

```flow
title: Hàng đợi hẹn giờ: worker chết, job được trả lại sau visibility timeout
actors: Service đơn hàng, Redis (delayed và processing), Worker 1, Worker 2
Service đơn hàng -> Redis (delayed và processing): ZADD delayed (10:15:00) cancel:order-1001 | Đơn tạo lúc 10:00.
Worker 1 -> Redis (delayed và processing): EVALSHA poll now=10:15:01 limit=50 vis=60s | Script chuyển job sang processing, điểm 10:16:01.
Redis (delayed và processing) --> Worker 1: cancel:order-1001
Worker 1 -x Worker 1: bị kill khi deploy, chưa ack
Worker 2 -> Redis (delayed và processing): EVALSHA reap now=10:16:05 | processing có job điểm 10:16:01 < now.
Redis (delayed và processing) -> Redis (delayed và processing): chuyển cancel:order-1001 về delayed với điểm now, attempts = 2
Worker 2 -> Redis (delayed và processing): EVALSHA poll | Lấy lại job.
Worker 2 -> Worker 2: huỷ đơn nếu vẫn chưa thanh toán (kiểm tra trong database) | Idempotent: worker 1 có thể đã huỷ trước khi chết.
Worker 2 -> Redis (delayed và processing): ZREM processing cancel:order-1001 | Ack.
```

Bốn câu hỏi: job sống tới khi được ack hoặc vào danh sách lỗi; poll và reap phải là script (nguyên tử); Redis mất dữ liệu thì job biến mất, nên **database là nguồn sự thật** (đơn có `status = PENDING` và `created_at`), kèm job đối soát quét database định kỳ để bắt job bị mất; lạm dụng không đáng kể, nhưng xử lý trùng là có thật nên handler phải idempotent (kiểm tra trạng thái đơn trong database trước khi huỷ).

**Hệ quả thực tế:** sorted set cho hẹn giờ chính xác tới giây với chi phí thấp; độ tin cậy đến từ visibility timeout, handler idempotent và đối soát với database, không từ Redis.

### 3.6 Chống gửi trùng và xử lý trùng

Hai bài toán gần giống nhau:

- **Request trùng từ client** (bấm hai lần, app thử lại): khoá idempotency `SET idem:<key> PROCESSING NX EX 86400`, lưu kết quả khi xong (bài 2.3 có code).
- **Message trùng từ hàng đợi** (giao ít nhất một lần): consumer ghi `SET seen:<messageId> 1 NX EX <thời gian có thể giao lại tối đa>` trước khi xử lý; trả `nil` thì bỏ qua.

TTL của key chống trùng phải **dài hơn khoảng thời gian bản trùng có thể xuất hiện**: app thử lại trong 24 giờ thì TTL ít nhất 24 giờ; Kafka có thể giao lại sau khi consumer group bị reset về nhiều ngày trước thì Redis không đủ, cần bảng trong database.

Với thao tác có tác dụng phụ lớn (trừ tiền), "đã thấy" phải được ghi **cùng transaction** với tác dụng phụ, tức là trong database; Redis chỉ làm lớp lọc nhanh phía trước.

**Hệ quả thực tế:** chọn TTL theo thời gian trùng lặp tối đa, và biết rằng Redis mất dữ liệu đồng nghĩa với mất bộ nhớ "đã thấy".

## 4. Sử dụng trong thực tế

Mục này hiện thực các thiết kế trên trong ShopNow (Spring Boot 3, Spring Data Redis, Lettuce).

### 4.1 Spring Session trên Redis

Thêm `spring-session-data-redis` và cấu hình:

```yaml
spring:
  session:
    redis:
      namespace: shopnow:session          # tiền tố key, tách khỏi service khác
      flush-mode: on-save                 # ghi Redis một lần cuối request
      save-mode: on-set-attribute         # chỉ ghi thuộc tính được setAttribute
      repository-type: default            # RedisSessionRepository; "indexed" nếu cần tìm theo người dùng
  data:
    redis:
      host: redis-session.shopnow.internal
      timeout: 500ms
server:
  servlet:
    session:
      timeout: 30m
      cookie:
        http-only: true
        secure: true
        same-site: lax
```

Đổi serializer mặc định (Java serialization) sang JSON bằng một bean tên cố định mà Spring Session tìm:

```java
@Bean("springSessionDefaultRedisSerializer")
RedisSerializer<Object> springSessionSerializer(ObjectMapper objectMapper) {
    return new GenericJackson2JsonRedisSerializer(objectMapper.copy()
        .registerModules(SecurityJackson2Modules.getModules(getClass().getClassLoader())));
}
```

Module Jackson của Spring Security cần cho đối tượng `SecurityContext` lưu trong session. Kiểm chứng: đăng nhập, `HGETALL shopnow:session:sessions:<id>` thấy JSON đọc được, `TTL` khoảng 1800 giây. Đo kích thước: `MEMORY USAGE` mỗi session nên dưới 2–3 KB; lớn hơn là ai đó đang nhét dữ liệu nghiệp vụ vào session.

### 4.2 Service OTP

Script xác minh (lưu ở `redis/otp-verify.lua`):

```lua
-- KEYS[1] = otp:attempts:{phone}   KEYS[2] = otp:code:{phone}
-- ARGV[1] = mã người dùng nhập   ARGV[2] = số lần tối đa   ARGV[3] = TTL bộ đếm (giây)
local attempts = tonumber(redis.call('GET', KEYS[1]) or '0')
if attempts >= tonumber(ARGV[2]) then
  return -2                                   -- đang bị khoá
end
local code = redis.call('GET', KEYS[2])
if not code then
  return -1                                   -- chưa gửi mã hoặc mã đã hết hạn
end
if code == ARGV[1] then
  redis.call('DEL', KEYS[1], KEYS[2])         -- mã dùng một lần
  return 1
end
local n = redis.call('INCR', KEYS[1])
if n == 1 then redis.call('EXPIRE', KEYS[1], ARGV[3]) end
return 0
```

Service Java gửi và xác minh mã:

```java
@Service
public class OtpService {
    private static final RedisScript<Long> VERIFY = RedisScript.of(new ClassPathResource("redis/otp-verify.lua"), Long.class);
    private final StringRedisTemplate redis;
    private final SmsGateway sms;
    private final SecureRandom random = new SecureRandom();

    public OtpService(StringRedisTemplate redis, SmsGateway sms) { this.redis = redis; this.sms = sms; }

    public void send(String phone) {
        String tag = "{" + phone + "}";
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent("otp:cooldown:" + tag, "1", Duration.ofSeconds(60))))
            throw new TooManyRequestsException("Vui lòng chờ 60 giây");
        Long today = redis.opsForValue().increment("otp:daily:" + tag + ":" + LocalDate.now());
        redis.expire("otp:daily:" + tag + ":" + LocalDate.now(), Duration.ofDays(1));
        if (today != null && today > 10) throw new TooManyRequestsException("Quá số lần gửi trong ngày");

        String code = String.format("%06d", random.nextInt(1_000_000));
        redis.opsForValue().set("otp:code:" + tag, code, Duration.ofMinutes(5));   // không chạm vào otp:attempts
        sms.send(phone, "Ma ShopNow: " + code);
    }

    public VerifyResult verify(String phone, String input) {
        String tag = "{" + phone + "}";
        Long r = redis.execute(VERIFY, List.of("otp:attempts:" + tag, "otp:code:" + tag), input, "5", "900");
        return switch (r.intValue()) {
            case 1 -> VerifyResult.OK;
            case 0 -> VerifyResult.WRONG;
            case -1 -> VerifyResult.EXPIRED;
            default -> VerifyResult.LOCKED;
        };
    }
}
```

Các quyết định: `SecureRandom` cho mã (không dùng `Random`); cooldown bằng `SET NX EX` (một lệnh, nguyên tử); giới hạn 10 mã mỗi ngày mỗi số để chặn "SMS pumping" (kẻ xấu dùng API gửi SMS của bạn tới số trả phí); bộ đếm sai TTL 15 phút, dài hơn mã 5 phút, và không bị xoá khi gửi lại. Thêm giới hạn theo IP ở tầng gateway. Kiểm chứng bằng test: sai 4 lần, gửi lại, sai thêm 1 lần phải trả `LOCKED`.

### 4.3 Chống dò mật khẩu theo tài khoản và IP

```java
public LoginDecision beforeLogin(String username, String ip) {
    long byIp = count("auth:fail:ip:" + ip);
    if (byIp >= 50) return LoginDecision.BLOCK;                      // một IP thử quá nhiều
    long byUser = count("auth:fail:user:" + username.toLowerCase());
    if (byUser >= 10) return LoginDecision.REQUIRE_CAPTCHA;          // không khoá cứng: tránh khoá người khác
    return LoginDecision.ALLOW;
}

public void onFailure(String username, String ip) {
    incrementWithTtl("auth:fail:ip:" + ip, Duration.ofMinutes(15));
    incrementWithTtl("auth:fail:user:" + username.toLowerCase(), Duration.ofMinutes(15));
}

public void onSuccess(String username) {
    redis.delete("auth:fail:user:" + username.toLowerCase());        // không xoá bộ đếm theo IP
}

private void incrementWithTtl(String key, Duration ttl) {
    redis.execute(INCR_WITH_TTL, List.of(key), Long.toString(ttl.toSeconds()));  // script INCR + EXPIRE lần đầu (bài 2.3)
}

private long count(String key) {
    String v = redis.opsForValue().get(key);
    return v == null ? 0 : Long.parseLong(v);
}
```

Vì sao `onSuccess` không xoá bộ đếm theo IP: kẻ tấn công có một tài khoản thật có thể đăng nhập đúng xen kẽ để reset bộ đếm IP. Username chuẩn hoá chữ thường để `Admin` và `admin` đếm chung. Địa chỉ IP phải lấy đúng từ header của load balancer tin cậy (`X-Forwarded-For` chỉ tin khi đi qua proxy của mình), nếu không kẻ tấn công tự đặt header để mỗi request một IP. Ngưỡng 10 và 50 là điểm khởi đầu, điều chỉnh theo log đăng nhập thật.

### 4.4 Gộp ghi lượt xem

Ghi lượt xem và job gộp mỗi phút:

```java
public void recordView(long productId) {
    redis.opsForHash().increment("stats:views:{pending}", Long.toString(productId), 1);
}

@Scheduled(fixedDelay = 60_000)
public void flushViews() {
    flushLeftovers();                                          // lô của lần chạy trước chưa xong
    String batch = "stats:views:{flushing}:" + System.currentTimeMillis();
    try {
        redis.rename("stats:views:{pending}", batch);           // nguyên tử: lượt mới vào hash pending mới
    } catch (RedisSystemException e) {
        return;                                                 // không có lượt xem nào trong phút qua
    }
    flushBatch(batch);
}

void flushBatch(String batch) {
    Map<Object, Object> counts = redis.opsForHash().entries(batch);   // vài nghìn field
    viewRepository.applyBatch(batch, counts);                         // một transaction: kiểm tra processed_batches, UPDATE, ghi id lô
    redis.unlink(batch);
}
```

`viewRepository.applyBatch` chạy trong một transaction PostgreSQL: nếu `processed_batches` đã có tên lô thì không cập nhật nữa (lô đã được ghi ở lần trước nhưng xoá Redis thất bại); nếu chưa, cộng lượt xem và ghi tên lô. `flushLeftovers` duyệt các hash `stats:views:{flushing}:*` (ít, có thể giữ tên trong một Set thay vì `SCAN`). Hash tag `{pending}`/`{flushing}` đặt cả hai key cùng slot để `RENAME` chạy được trên Cluster; mọi lượt xem dồn vào một key nên đây là key nóng về ghi, nhưng `HINCRBY` vài nghìn lần mỗi giây vẫn rất nhẹ với Redis. Nếu lên hàng trăm nghìn lần mỗi giây, chia thành N hash `{pending:0}`..`{pending:7}` theo id sản phẩm.

### 4.5 Hàng đợi hẹn giờ

Ba script: lấy việc, trả việc quá hạn, và ack (một lệnh `ZREM` là đủ). Script lấy việc:

```lua
-- KEYS[1] = dq:{orders}:delayed   KEYS[2] = dq:{orders}:processing
-- ARGV[1] = now (ms)   ARGV[2] = số job tối đa   ARGV[3] = visibility timeout (ms)
local jobs = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', ARGV[1], 'LIMIT', 0, tonumber(ARGV[2]))
local deadline = tonumber(ARGV[1]) + tonumber(ARGV[3])
for _, job in ipairs(jobs) do
  redis.call('ZREM', KEYS[1], job)
  redis.call('ZADD', KEYS[2], deadline, job)
end
return jobs
```

Script trả việc quá hạn, giới hạn số job mỗi lần để không chặn Redis (bài 2.3):

```lua
-- KEYS[1] = processing   KEYS[2] = delayed   KEYS[3] = dq:{orders}:attempts (hash)   KEYS[4] = dq:{orders}:dead
-- ARGV[1] = now (ms)   ARGV[2] = số lần thử tối đa
local expired = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', ARGV[1], 'LIMIT', 0, 100)
for _, job in ipairs(expired) do
  redis.call('ZREM', KEYS[1], job)
  local n = redis.call('HINCRBY', KEYS[3], job, 1)
  if n >= tonumber(ARGV[2]) then
    redis.call('LPUSH', KEYS[4], job)          -- quá số lần thử: chờ người xử lý
  else
    redis.call('ZADD', KEYS[2], ARGV[1], job)  -- chạy lại ngay
  end
end
return #expired
```

Worker Java:

```java
@Scheduled(fixedDelay = 1_000)
public void poll() {
    long now = System.currentTimeMillis();
    List<String> jobs = redis.execute(POLL, List.of(DELAYED, PROCESSING),
                                      Long.toString(now), "50", "60000");
    for (String job : jobs) {
        try {
            handler.handle(job);                                // ví dụ: cancel:order-1001
            redis.opsForZSet().remove(PROCESSING, job);         // ack
            redis.opsForHash().delete(ATTEMPTS, job);
        } catch (Exception e) {
            log.warn("Job {} lỗi, sẽ được thử lại sau visibility timeout", job, e);
        }
    }
}
```

Điểm quyết định: dùng thời gian của ứng dụng truyền vào script (đồng hồ các instance phải đồng bộ NTP; lệch vài giây chấp nhận được với huỷ đơn 15 phút); visibility timeout 60 giây lớn hơn thời gian xử lý tối đa một job; handler kiểm tra trạng thái đơn trong database và chỉ huỷ khi còn `PENDING`, nên chạy hai lần không sao; script `RedisScript<List>` cần khai báo kiểu trả về `List.class`.

### 4.6 Đối soát: database là nguồn sự thật

Vì Redis có thể mất job (failover mất ghi, xoá nhầm), ShopNow chạy một job đối soát mỗi 5 phút:

```sql
-- Đơn quá hạn thanh toán mà vẫn PENDING: job huỷ đã bị mất hoặc lỗi
SELECT id FROM orders
WHERE status = 'PENDING'
  AND created_at < now() - interval '20 minutes'
ORDER BY created_at
LIMIT 500;
```

Mỗi đơn tìm được được huỷ trực tiếp (cùng handler idempotent) và tăng metric `delayed_queue.reconciled`. Metric này lớn hơn 0 thường xuyên là dấu hiệu hàng đợi Redis đang mất job, cần điều tra. Ngưỡng 20 phút (lớn hơn 15 phút hẹn giờ cộng biên) để không tranh việc với hàng đợi bình thường. Truy vấn cần index `(status, created_at)`.

### 4.7 Cờ tính năng và cấu hình đọc nhiều

Cờ tính năng được đọc ở mọi request; gọi Redis mỗi lần là lãng phí. ShopNow lưu cờ trong database, nạp vào hash `config:flags` trên Redis khi thay đổi, mỗi instance giữ bản trong bộ nhớ và làm mới khi nhận thông báo Pub/Sub hoặc mỗi 30 giây:

```java
@Scheduled(fixedDelay = 30_000)
void refreshFlags() {
    Map<Object, Object> raw = redis.opsForHash().entries("config:flags");
    if (!raw.isEmpty()) flags = Map.copyOf(raw);          // Redis lỗi hoặc trống: giữ bản cũ
}
```

Giữ bản cũ khi Redis lỗi là quyết định quan trọng: một sự cố Redis không được làm mọi cờ quay về mặc định (có thể bật tính năng chưa sẵn sàng).

### 4.8 Danh sách kiểm tra trước khi dùng Redis cho một bài toán mới

1. Liệt kê mọi key, kiểu dữ liệu, TTL, và ai ghi, ai đọc.
2. Đánh dấu thao tác cần nguyên tử; viết Lua hoặc dùng lệnh có điều kiện.
3. Viết ra điều xảy ra nếu Redis mất toàn bộ dữ liệu của bài toán này; nếu không chấp nhận được, chỉ ra nguồn sự thật và cơ chế đối soát.
4. Viết ra cách kẻ xấu lạm dụng (dò, spam, khoá người khác, làm đầy bộ nhớ) và giới hạn tương ứng.
5. Ước lượng bộ nhớ (bài 3.3) và chọn instance có policy phù hợp.
6. Định nghĩa metric và cảnh báo trước khi ra mắt.

## 5. Bẫy thường gặp và sự cố

### 5.1 Gửi lại OTP xoá bộ đếm lần sai

- **Triệu chứng:** báo cáo bảo mật: một số tài khoản bị đăng nhập trái phép bằng OTP; log thấy hàng trăm lần xin mã cho cùng số điện thoại.
- **Nguyên nhân:** hàm gửi mã gọi `DEL otp:attempts:<phone>`; mỗi lần xin mã mới được thêm 5 lần thử.
- **Phát hiện:** log `otp.resend` và `otp.verify.wrong` theo số điện thoại; tỉ lệ xin lại mã bất thường.
- **Khắc phục:** bỏ xoá bộ đếm, khoá tạm các số có hành vi bất thường, buộc đăng nhập lại.
- **Phòng ngừa:** bảng vòng đời key (mục 3.2); test kiểm tra gửi lại không reset bộ đếm; giới hạn gửi theo ngày.

### 5.2 Chi phí SMS tăng vọt

- **Triệu chứng:** hoá đơn SMS tháng tăng gấp mười; phần lớn tin gửi tới đầu số quốc tế lạ.
- **Nguyên nhân:** API gửi OTP chỉ có cooldown 60 giây theo số; kẻ xấu dùng hàng nghìn số khác nhau (SMS pumping).
- **Phát hiện:** metric số SMS theo quốc gia, theo IP; đỉnh bất thường.
- **Khắc phục:** chặn đầu số không phục vụ, giới hạn theo IP.
- **Phòng ngừa:** giới hạn theo IP, theo thiết bị, theo ngày, theo quốc gia; CAPTCHA khi vượt ngưỡng; cảnh báo chi phí.

### 5.3 Kẻ xấu khoá tài khoản người khác

- **Triệu chứng:** một nhóm khách VIP liên tục báo "tài khoản bị khoá" dù không làm gì.
- **Nguyên nhân:** khoá cứng sau 10 lần sai theo tài khoản; ai biết username đều khoá được.
- **Phát hiện:** lần sai đến từ IP không liên quan tới chủ tài khoản.
- **Khắc phục:** mở khoá, chuyển sang CAPTCHA khi vượt ngưỡng.
- **Phòng ngừa:** phản ứng theo bậc, đếm theo cặp tài khoản và thiết bị tin cậy (mục 3.3).

### 5.4 Đơn bị huỷ hai lần, gửi hai email

- **Triệu chứng:** khách nhận hai email "đơn đã bị huỷ"; log có hai lần xử lý cùng job cách nhau 60 giây.
- **Nguyên nhân:** handler chạy lâu hơn visibility timeout (gọi dịch vụ email chậm), job dọn dẹp trả job về hàng đợi, worker khác chạy lại; handler không idempotent.
- **Phát hiện:** log theo job id; thời gian xử lý vượt timeout.
- **Khắc phục:** handler kiểm tra trạng thái trong database trước khi huỷ và gửi email.
- **Phòng ngừa:** visibility timeout lớn hơn thời gian xử lý tối đa (có timeout cho lời gọi ra ngoài); handler idempotent; gửi email qua outbox thay vì trực tiếp trong handler.

### 5.5 Lượt xem mất sau khi Redis khởi động lại

- **Triệu chứng:** báo cáo lượt xem có một khoảng trống gần như bằng 0 trong vài phút; trùng thời điểm Redis restart.
- **Nguyên nhân:** hash `pending` nằm trên instance không persistence; restart mất phần chưa gộp.
- **Phát hiện:** đối chiếu với log truy cập (nguồn độc lập).
- **Khắc phục:** chấp nhận hoặc ước lượng bù từ log truy cập.
- **Phòng ngừa:** ghi rõ trong tài liệu số liệu có thể mất tối đa một chu kỳ gộp; số liệu không được mất thì ghi vào log bền (Kafka) thay vì Redis.

### 5.6 Session phình to làm Redis chậm

- **Triệu chứng:** độ trễ mọi request tăng dần qua vài tháng; băng thông mạng Redis cao bất thường.
- **Nguyên nhân:** session chứa giỏ hàng, danh sách sản phẩm đã xem, kết quả tìm kiếm; mỗi session vài chục KB, đọc và ghi mỗi request.
- **Phát hiện:** `MEMORY USAGE` lấy mẫu session; `--bigkeys` trên `redis-session`.
- **Khắc phục:** chuyển dữ liệu nghiệp vụ ra key riêng (giỏ hàng là hash riêng, bài 1.2).
- **Phòng ngừa:** quy tắc review: session chỉ chứa định danh và quyền; cảnh báo kích thước session trung bình.

## 6. Trade-off, so sánh và khi nào không dùng

| Bài toán | Redis | Database | Chọn Redis khi |
|---|---|---|---|
| Session | Nhanh, TTL sẵn | Ghi mỗi request, cần dọn | Gần như luôn luôn, hoặc dùng token không trạng thái |
| OTP, giới hạn thử | TTL và nguyên tử dễ | Phải tự dọn dữ liệu hết hạn | Luôn luôn |
| Chống trùng | Rất nhanh, có TTL | Bền, giao dịch cùng tác dụng phụ | Làm lớp lọc nhanh; thanh toán thêm bảng trong database |
| Đếm tần suất cao | Gộp ghi, không tranh khoá | Tranh khoá hàng nóng | Số liệu chịu được mất một chu kỳ |
| Hàng đợi hẹn giờ | Chính xác, rẻ | `SKIP LOCKED`, bền, giao dịch | Khối lượng lớn; vẫn đối soát với database |

## 7. Vận hành production

| Bài toán | Metric | Cảnh báo khi |
|---|---|---|
| Session | Kích thước session trung bình, số session | Kích thước tăng; số session giảm đột ngột (mất dữ liệu) |
| OTP | Số mã gửi theo giờ, theo quốc gia; tỉ lệ khoá | Đỉnh bất thường; chi phí SMS |
| Chống dò | Số tài khoản cần CAPTCHA, số IP bị chặn | Tăng đột biến (đang bị tấn công) |
| Gộp ghi | Độ tuổi lô `flushing` cũ nhất, số lô bỏ qua do trùng | Lô cũ hơn 5 phút |
| Hàng đợi hẹn giờ | Độ trễ tới hạn (bây giờ − điểm nhỏ nhất của `delayed`), kích thước `processing`, độ dài danh sách lỗi, số đơn đối soát | Trễ > 1 phút; danh sách lỗi > 0; đối soát > 0 thường xuyên |

Độ trễ tới hạn tính bằng `ZRANGE dq:{orders}:delayed 0 0 WITHSCORES` lấy phần tử có điểm nhỏ nhất: nếu điểm đó cũ hơn hiện tại nhiều, worker không theo kịp hoặc đã dừng. Checklist ra mắt: bảng vòng đời key đã review; test đồng thời cho thao tác nguyên tử; test "Redis trống" cho từng bài toán; dashboard và cảnh báo có trước ngày ra mắt.

## 8. Góc phỏng vấn

:::interview "Thiết kế OTP, giới hạn số lần đăng nhập sai và chống gửi trùng bằng Redis thế nào?"
OTP: mã ở `otp:code:{phone}` TTL 5 phút, bộ đếm sai ở key riêng TTL dài hơn và không reset khi gửi lại, cooldown gửi bằng `SET NX EX 60`, giới hạn số mã mỗi ngày để chặn SMS pumping; xác minh bằng Lua: kiểm tra khoá, so mã, tăng bộ đếm, xoá khi đúng. Đăng nhập sai: bộ đếm theo tài khoản và theo IP với TTL cửa sổ, phản ứng theo bậc (CAPTCHA) để không bị dùng khoá người khác. Chống trùng: `SET idem:<key> PROCESSING NX EX` với TTL dài hơn thời gian thử lại tối đa, lưu kết quả để trả lại; thao tác tiền thì ghi "đã xử lý" trong database cùng transaction.
:::

:::interview "Làm hàng đợi hẹn giờ bằng Redis thế nào để job không mất và không chạy trùng?"
Sorted set với điểm là thời điểm tới hạn. Worker lấy job bằng Lua: lấy các phần tử điểm ≤ bây giờ, chuyển sang sorted set `processing` với điểm là hạn visibility, nên hai worker không lấy cùng job. Xử lý xong thì `ZREM` (ack). Job dọn dẹp trả job quá hạn visibility về hàng đợi, đếm số lần thử, quá ngưỡng thì vào danh sách lỗi. Không chạy trùng tuyệt đối được (at-least-once), nên handler idempotent. Không mất: Redis có thể mất dữ liệu, nên database là nguồn sự thật và có job đối soát.
:::

## Key takeaways

- Với mỗi bài toán, viết bảng key, TTL, thao tác nguyên tử, điều xảy ra khi Redis mất dữ liệu, và cách bị lạm dụng.
- OTP: bộ đếm sai có vòng đời riêng, không reset khi gửi lại; xác minh bằng Lua; giới hạn gửi theo ngày và IP.
- Chống dò mật khẩu đếm theo tài khoản và IP, phản ứng theo bậc để không thành công cụ khoá người khác.
- Gộp ghi bộ đếm bằng `HINCRBY` + `RENAME`, chống ghi trùng bằng id lô trong cùng transaction database.
- Hàng đợi hẹn giờ: sorted set, visibility timeout, handler idempotent, và đối soát với database.
