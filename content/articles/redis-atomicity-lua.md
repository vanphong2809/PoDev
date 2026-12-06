---
id: art-redis-atomicity-lua
slug: redis-atomicity-lua
title: "Nguyên tử trong Redis: MULTI/EXEC, WATCH, Lua script và Redis Functions"
summary: "Vì sao đọc rồi ghi bằng hai lệnh gây bán vượt, MULTI/EXEC không rollback, WATCH làm optimistic locking, Lua chạy nguyên tử trên server, script chạy lâu chặn Redis, NOSCRIPT, Lua trong Cluster và Redis Functions."
topic: redis
subtopic: "Nguyên tử"
level: intermediate
readTimeMin: 25
tags: [redis, atomicity, multi-exec, watch, lua, redis-functions, idempotency]
updatedAt: 2026-11-13
relatedQuestions: [q-redis-17, q-redis-18]
relatedArticles: [redis-performance-internals, redis-caching-patterns, redis-real-world-problems, system-design-flash-sale, redis-distributed-lock, redis-cluster-hash-slots, redis-strings-counters]
---

Mỗi lệnh Redis là nguyên tử, nhưng nghiệp vụ thật hiếm khi gói gọn trong một lệnh: kiểm tra tồn kho rồi trừ, kiểm tra số lần thử rồi tăng, đọc version rồi ghi. Giữa hai lệnh, client khác có thể chen vào, và đó là nơi sinh ra bán vượt, trừ tiền hai lần, đếm sai. Bài này đi qua các công cụ Redis cung cấp để nhiều bước chạy như một bước, cái giá của từng công cụ, và các sự cố khi dùng sai.

## 1. Tổng quan: nguyên tử trong Redis là gì và tại sao cần

Mục này nêu bài toán cụ thể của ShopNow và các lựa chọn để giải nó.

### 1.1 Vấn đề cần giải quyết

Flash sale bán 500 chiếc tai nghe. Phiên bản đầu của code giữ chỗ làm hai bước: `GET stock:sku-7`, nếu lớn hơn 0 thì `DECR stock:sku-7`. Trong 2 phút đầu, có 20.000 request mỗi giây. Hàng trăm request đọc được `stock = 1` gần như cùng lúc, tất cả đều thấy "còn hàng", tất cả đều `DECR`. Kết thúc chương trình, tồn kho trong Redis là −137: ShopNow bán vượt 137 chiếc và phải gọi điện xin lỗi từng khách.

Một bài toán khác: API thanh toán nhận `Idempotency-Key` để client thử lại an toàn. Code kiểm tra `EXISTS idem:{key}`, chưa có thì xử lý rồi `SET`. Khi mạng chập chờn, client gửi lại hai request cách nhau 20 ms; cả hai thấy key chưa có, cả hai tạo giao dịch.

### 1.2 Nguyên tử trong Redis là gì

Một thao tác **nguyên tử** (atomic) là thao tác mà các client khác chỉ thấy trạng thái trước hoặc sau nó, không bao giờ thấy trạng thái nửa chừng, và không thể chen vào giữa. Trong Redis, vì lệnh được thực thi tuần tự trên một luồng, **mỗi lệnh** tự nhiên là nguyên tử. Để **nhiều bước** cũng nguyên tử, Redis có ba công cụ: lệnh gộp sẵn điều kiện (`SET NX`, `INCR`), transaction `MULTI`/`EXEC` kèm `WATCH`, và **script Lua** (hoặc **Redis Functions**) chạy trọn trên server.

Hình dung một **quầy giao dịch ngân hàng chỉ có một giao dịch viên**. Mỗi phiếu là một lệnh, được xử lý xong mới tới phiếu sau. Nếu bạn cần "kiểm tra số dư rồi rút", nộp hai phiếu riêng thì người khác có thể chen phiếu vào giữa. Lua giống như nộp một phiếu có ghi sẵn điều kiện: "nếu số dư đủ thì rút, không thì thôi", giao dịch viên làm trọn trong một lần.

### 1.3 Dùng để làm gì

- Giữ chỗ và trừ tồn kho không bán vượt.
- Khoá idempotency để request thử lại không bị xử lý hai lần.
- Bộ đếm có thời hạn (`INCR` kèm `EXPIRE` lần đầu) cho OTP, rate limit.
- Ghi cache có điều kiện theo version (bài 2.2), trả khoá đúng chủ (`redis-distributed-lock`).
- Di chuyển phần tử giữa các cấu trúc (hàng đợi hẹn giờ, bài 3.4).

### 1.4 Vì sao chọn công cụ nào (và khi nào không)

| Công cụ | Nguyên tử | Đọc rồi quyết định được không | Chi phí, rủi ro |
|---|---|---|---|
| Một lệnh có điều kiện (`SET NX`, `INCR`, `GETDEL`) | Có | Có, trong phạm vi lệnh | Thấp nhất; nên thử trước |
| `MULTI`/`EXEC` | Có (chạy liền), không rollback | Không, kết quả chỉ có sau `EXEC` | Thấp |
| `WATCH` + `MULTI`/`EXEC` | Có, huỷ nếu key đổi | Có, đọc trước `MULTI` | Thử lại khi tranh chấp cao |
| Lua `EVAL` / Functions | Có, chạy trọn | Có, logic tuỳ ý | Script dài chặn Redis |

Khi nào **không** dùng Redis để bảo đảm nguyên tử: khi phải nguyên tử cùng lúc với database (trừ tồn kho trong Redis **và** tạo đơn trong PostgreSQL). Redis không tham gia transaction của database; cần thiết kế bù trừ, outbox hoặc coi database là nguồn sự thật (`system-design-flash-sale`).

### 1.5 Bài viết này đi qua những gì

- Lệnh đơn có điều kiện thay cho đọc rồi ghi.
- `MULTI`/`EXEC`: chạy liền nhưng không rollback; `WATCH` làm optimistic locking.
- Lua: chạy nguyên tử thế nào, script cache, script chạy lâu, Cluster.
- Redis Functions (7.0).
- Code Spring: trừ tồn kho, idempotency, bộ đếm có hạn, test đồng thời.
- Năm sự cố điển hình.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Race condition | Kết quả sai do các bước của nhiều client xen kẽ | Hai request cùng thấy `stock = 1` |
| Check-then-act | Kiểu code đọc điều kiện rồi hành động bằng lệnh riêng | `GET` rồi `DECR` |
| `MULTI` / `EXEC` | Mở transaction, xếp lệnh vào hàng, chạy liền khi `EXEC` | `MULTI`, `INCR a`, `INCR b`, `EXEC` |
| `WATCH` | Theo dõi key; nếu bị đổi trước `EXEC` thì transaction bị huỷ | Optimistic locking |
| `EVAL` | Chạy script Lua với danh sách key và tham số | `EVAL "..." 1 stock:sku-7 1` |
| `KEYS` / `ARGV` | Mảng tên key và tham số truyền vào script | `KEYS[1]`, `ARGV[1]` |
| `EVALSHA` | Chạy script đã nạp theo mã SHA1, đỡ gửi lại nội dung | Lỗi `NOSCRIPT` nếu chưa nạp |
| Redis Functions | Thư viện hàm Lua nạp sẵn, lưu bền và replicate (7.0+) | `FCALL reserve 1 stock:sku-7 1` |
| `BUSY` | Lỗi Redis trả cho client khi một script chạy quá ngưỡng | Script vòng lặp lớn |

Mô hình tư duy: **nguyên tử ≠ rollback**. Redis bảo đảm không ai chen vào giữa, nhưng nếu một bước giữa chừng lỗi, các bước đã chạy **không được hoàn tác**. Thiết kế script và transaction sao cho kiểm tra mọi điều kiện trước, ghi sau.

## 3. Cơ chế hoạt động

Mục này đi từ công cụ đơn giản nhất tới linh hoạt nhất.

### 3.1 Lệnh đơn có điều kiện

Rất nhiều "đọc rồi ghi" có sẵn một lệnh tương đương:

| Ý định | Hai lệnh (sai) | Một lệnh (đúng) |
|---|---|---|
| Ghi nếu chưa tồn tại | `EXISTS` rồi `SET` | `SET key v NX EX 60` |
| Tăng bộ đếm | `GET` rồi `SET n+1` | `INCR`, `INCRBY`, `HINCRBY` |
| Đọc rồi xoá (mã dùng một lần) | `GET` rồi `DEL` | `GETDEL` (6.2+) |
| Đọc giá trị cũ khi ghi mới | `GET` rồi `SET` | `SET key v GET` (6.2+) |
| Chuyển phần tử giữa hai list | `RPOP` rồi `LPUSH` | `LMOVE` (6.2+) |
| Thêm vào sorted set nếu điểm lớn hơn | `ZSCORE` rồi `ZADD` | `ZADD key GT score member` (6.2+) |

Lệnh có điều kiện vừa nguyên tử vừa chỉ tốn một round trip. Bài toán idempotency ở mục 1.1 được giải ngay bằng `SET idem:{key} PROCESSING NX EX 86400`: chỉ một request nhận `OK`, request kia nhận `nil`.

**Hệ quả thực tế:** trước khi viết transaction hay Lua, tra danh sách tuỳ chọn của lệnh (`NX`, `XX`, `GT`, `LT`, `GET`, `KEEPTTL`); phần lớn trường hợp đã có sẵn.

### 3.2 `MULTI`/`EXEC`: chạy liền, không rollback

Khi client gửi `MULTI`, Redis chuyển kết nối đó sang chế độ xếp hàng:

1. Mỗi lệnh sau `MULTI` được kiểm tra cú pháp rồi xếp vào hàng đợi của kết nối; Redis trả `QUEUED` thay vì kết quả.
2. Khi nhận `EXEC`, Redis chạy toàn bộ hàng đợi liền một mạch, không lệnh nào của client khác xen vào, rồi trả mảng kết quả.
3. `DISCARD` huỷ hàng đợi.

Hai loại lỗi xử lý khác nhau:

- **Lỗi khi xếp hàng** (sai tên lệnh, sai số tham số): từ Redis 2.6.5, `EXEC` bị từ chối với `EXECABORT`, không lệnh nào chạy.
- **Lỗi khi chạy** (ví dụ `INCR` trên key đang chứa hash, lỗi `WRONGTYPE`): lệnh đó lỗi, **các lệnh khác vẫn chạy và không được hoàn tác**. Redis không có rollback.

Giới hạn lớn nhất: trong `MULTI`, bạn **không đọc được kết quả giữa chừng** để quyết định bước sau, vì mọi kết quả chỉ có sau `EXEC`. Vì vậy `MULTI`/`EXEC` một mình không giải được bài toán "kiểm tra tồn kho rồi trừ".

**Hệ quả thực tế:** dùng `MULTI`/`EXEC` khi cần nhiều lệnh ghi xảy ra cùng nhau (ghi đơn giữ chỗ và tăng bộ đếm), không dùng khi cần điều kiện; và đừng mô tả nó là "transaction ACID" trong phỏng vấn.

### 3.3 `WATCH`: optimistic locking

`WATCH key` đánh dấu key trên kết nối hiện tại. Nếu key bị client nào khác sửa trước khi `EXEC` chạy, `EXEC` trả `nil` (transaction bị huỷ, không lệnh nào chạy), client đọc lại và thử lại. Sơ đồ dưới cho thấy hai client cùng trừ số dư thẻ quà tặng:

```flow
title: WATCH: client đến sau bị huỷ transaction và phải thử lại
actors: Client A, Redis, Client B
Client A -> Redis: WATCH giftcard:G1 rồi GET giftcard:G1 | Số dư 300.000.
Client B -> Redis: WATCH giftcard:G1 rồi GET giftcard:G1 | Cũng đọc 300.000.
Client A -> Redis: MULTI / DECRBY giftcard:G1 200000 / EXEC | Key chưa bị đổi: chạy.
Redis --> Client A: [100000] | Số dư còn 100.000.
Client B -> Redis: MULTI / DECRBY giftcard:G1 200000 / EXEC | Key đã bị A sửa sau khi B WATCH.
Redis --> Client B: (nil) | Huỷ: không lệnh nào chạy.
Client B -> Redis: WATCH, GET giftcard:G1 | Thử lại: đọc 100.000.
Client B -> Client B: 100.000 < 200.000, từ chối thanh toán | Không bao giờ âm.
```

Các bước từ phía client: `WATCH`, đọc, tính toán ở ứng dụng, `MULTI`, ghi, `EXEC`, nếu `nil` thì lặp lại (có giới hạn số lần). Chi phí: tối thiểu 3 round trip mỗi lần thử, và khi **tranh chấp cao** (key flash sale), phần lớn lần thử bị huỷ, client thử lại liên tục, thông lượng giảm mạnh. Với Lettuce trong Spring, `WATCH`/`MULTI`/`EXEC` phải chạy trên **cùng một kết nối** độc chiếm, qua `SessionCallback` (mục 4.3).

**Hệ quả thực tế:** `WATCH` hợp với key ít tranh chấp và logic phức tạp ở ứng dụng; key nóng dùng Lua.

### 3.4 Lua: logic chạy trọn trên server

`EVAL script numkeys key... arg...` gửi một script Lua tới Redis. Redis chạy script trên luồng chính, **trọn vẹn**, không lệnh nào khác xen vào. Bên trong script, `redis.call('GET', KEYS[1])` gọi lệnh Redis và nhận kết quả ngay, nên script đọc được rồi quyết định ghi. Sơ đồ dưới cho thấy giữ chỗ flash sale bằng một script:

```flow
title: Script Lua giữ chỗ: kiểm tra và trừ tồn kho trong một bước
actors: Request 1, Request 2, Redis (luồng chính)
Request 1 -> Redis (luồng chính): EVALSHA reserve 2 stock:sku-7 holds:sku-7 user-42 1 | Tồn kho đang là 1.
Redis (luồng chính) -> Redis (luồng chính): GET stock = 1, đủ hàng, DECRBY, HSET holds user-42 | Toàn bộ trong một lần chạy script.
Request 2 -> Redis (luồng chính): EVALSHA reserve ... user-77 1 | Tới khi script 1 đang chạy: phải chờ.
Redis (luồng chính) --> Request 1: 1 (giữ chỗ thành công)
Redis (luồng chính) -> Redis (luồng chính): GET stock = 0, không đủ hàng | Script 2 bắt đầu sau khi script 1 xong.
Redis (luồng chính) --> Request 2: 0 (hết hàng) | Không bao giờ âm.
note: Không có khoảnh khắc nào hai request cùng thấy stock = 1
```

Những điều cần biết về Lua trong Redis:

- **Truyền key qua `KEYS`**, không ghép tên key trong script. Redis (và Cluster) dựa vào `KEYS` để biết script đụng key nào; Cluster yêu cầu mọi key cùng slot, nếu không trả lỗi `CROSSSLOT` (dùng hash tag `{sku-7}`, bài 3.2).
- **Lỗi giữa chừng không rollback:** `redis.call` gặp lỗi thì script dừng và trả lỗi, nhưng các lệnh ghi đã chạy trước đó vẫn giữ. Kiểm tra hết điều kiện trước khi ghi lệnh đầu tiên.
- **Script cache:** `SCRIPT LOAD` hoặc lần `EVAL` đầu lưu script theo SHA1; `EVALSHA sha` chạy mà không gửi lại nội dung. Cache này **không bền**: restart hoặc failover sang replica có thể làm `EVALSHA` trả `NOSCRIPT`. Client phải bắt lỗi đó và gửi lại bằng `EVAL`; `RedisTemplate.execute(RedisScript, ...)` của Spring làm sẵn việc này.
- **Replication:** từ Redis 7.0, Redis luôn replicate **kết quả** của script (các lệnh ghi thực tế) chứ không replicate cả script, nên script dùng thời gian hay số ngẫu nhiên không còn làm replica lệch dữ liệu.
- **Kiểu trả về:** số Lua chuyển thành integer (phần thập phân bị cắt), `false` thành nil, bảng thành mảng. Muốn trả số thực, trả chuỗi.

**Hệ quả thực tế:** Lua là công cụ chính cho "kiểm tra rồi ghi" trên key nóng; giữ script ngắn, O(1) hoặc O(log N), không vòng lặp trên cấu trúc lớn.

### 3.5 Script chạy lâu và lỗi `BUSY`

Vì script chiếm luồng chính, script chạy 3 giây là Redis đứng 3 giây. Redis có ngưỡng `busy-reply-threshold` (tên cũ `lua-time-limit`, mặc định 5000 ms):

1. Trước ngưỡng, các client khác chỉ đơn giản là chờ.
2. Quá ngưỡng, Redis bắt đầu nhận lệnh từ client khác nhưng trả lỗi `BUSY Redis is busy running a script` cho hầu hết lệnh; chỉ cho phép `SCRIPT KILL` và `SHUTDOWN NOSAVE`.
3. `SCRIPT KILL` dừng được script **chưa ghi gì**. Script đã ghi thì không thể dừng mà vẫn giữ dữ liệu nhất quán; lựa chọn duy nhất là `SHUTDOWN NOSAVE` (tắt Redis không lưu, mất dữ liệu kể từ lần lưu cuối).

Script có thể khai báo cờ ở dòng đầu (Redis 7.0+), ví dụ `#!lua flags=no-writes` cho script chỉ đọc, để chạy được bằng `EVAL_RO` trên replica.

**Hệ quả thực tế:** đặt giới hạn trong chính script (xử lý tối đa N phần tử mỗi lần gọi, client gọi lặp lại), và test script với dữ liệu kích thước production trước khi deploy.

### 3.6 Redis Functions

Redis 7.0 thêm **Functions**: thư viện hàm Lua được nạp bằng `FUNCTION LOAD`, gọi bằng `FCALL tên numkeys key... arg...`. Khác với script `EVAL`:

| | `EVAL` / `EVALSHA` | Functions |
|---|---|---|
| Nạp | Gửi kèm mỗi lần hoặc cache theo SHA, không bền | `FUNCTION LOAD`, lưu trong RDB/AOF, replicate tới replica |
| Gọi | Theo nội dung hoặc SHA | Theo tên hàm |
| Quản lý phiên bản | Ứng dụng tự lo | Thư viện có tên, `FUNCTION LOAD REPLACE` để cập nhật |
| `NOSCRIPT` sau failover | Có thể | Không, vì hàm đã được replicate |

Đổi lại, Functions là **trạng thái của server**: cần quy trình deploy riêng (CI nạp thư viện trước khi deploy ứng dụng gọi hàm mới), và dịch vụ managed hay phiên bản Redis cũ có thể chưa hỗ trợ.

**Hệ quả thực tế:** script ít, gắn chặt với một ứng dụng thì `EVAL` qua `RedisTemplate` là đủ; nhiều ứng dụng dùng chung logic hoặc muốn tránh hẳn `NOSCRIPT` thì cân nhắc Functions.

## 4. Sử dụng trong thực tế

Mục này viết các thao tác nguyên tử chính của ShopNow bằng Spring Data Redis.

### 4.1 Script giữ chỗ flash sale

Script Lua dưới kiểm tra số lượng hợp lệ, kiểm tra người dùng chưa giữ chỗ, kiểm tra tồn kho, rồi mới ghi. Để ý mọi kiểm tra đứng trước lệnh ghi đầu tiên.

```lua
-- KEYS[1] = stock:{sku-7}   KEYS[2] = holds:{sku-7}
-- ARGV[1] = userId          ARGV[2] = số lượng
local qty = tonumber(ARGV[2])
if not qty or qty <= 0 or qty > 2 then
  return -3                                   -- số lượng không hợp lệ (tối đa 2 mỗi người)
end
if redis.call('HEXISTS', KEYS[2], ARGV[1]) == 1 then
  return -2                                   -- đã giữ chỗ rồi
end
local stock = tonumber(redis.call('GET', KEYS[1]) or '0')
if stock < qty then
  return -1                                   -- không đủ hàng
end
redis.call('DECRBY', KEYS[1], qty)
redis.call('HSET', KEYS[2], ARGV[1], qty)
return stock - qty                            -- tồn kho còn lại
```

Phía Java, script được nạp từ file và gọi qua `RedisTemplate`:

```java
@Component
public class FlashSaleReservation {
    private static final RedisScript<Long> RESERVE =
        RedisScript.of(new ClassPathResource("redis/reserve.lua"), Long.class);
    private final StringRedisTemplate redis;

    public FlashSaleReservation(StringRedisTemplate redis) { this.redis = redis; }

    public ReserveResult reserve(String sku, long userId, int qty) {
        String tag = "{" + sku + "}";                       // hash tag: hai key cùng slot
        Long r = redis.execute(RESERVE, List.of("stock:" + tag, "holds:" + tag),
                               Long.toString(userId), Integer.toString(qty));
        return switch (r.intValue()) {
            case -3 -> ReserveResult.INVALID_QUANTITY;
            case -2 -> ReserveResult.ALREADY_RESERVED;
            case -1 -> ReserveResult.SOLD_OUT;
            default -> ReserveResult.reserved(r);
        };
    }
}
```

Các quyết định: hash tag `{sku-7}` để chạy được trên Cluster; `RedisTemplate.execute` dùng `EVALSHA` và tự gửi lại bằng `EVAL` khi gặp `NOSCRIPT`; mã trả về âm cho từng lý do thất bại để API trả thông báo đúng. Redis chỉ là **cổng giữ chỗ**; đơn hàng chính thức vẫn được tạo trong PostgreSQL, và suất giữ quá hạn được trả lại (`system-design-flash-sale` mô tả toàn bộ luồng).

### 4.2 Khoá idempotency cho API thanh toán

Client gửi `Idempotency-Key`. Request đầu tiên giành quyền xử lý bằng `SET NX`; request trùng nhận kết quả đã lưu hoặc mã "đang xử lý":

```java
public PaymentResponse pay(String idemKey, PaymentRequest request) {
    String key = "pay:idem:" + idemKey;
    Boolean first = redis.opsForValue().setIfAbsent(key, "PROCESSING", Duration.ofHours(24));
    if (!Boolean.TRUE.equals(first)) {
        String existing = redis.opsForValue().get(key);
        if ("PROCESSING".equals(existing)) throw new RequestInProgressException(idemKey); // 409
        return json.read(existing, PaymentResponse.class);                                // trả lại kết quả cũ
    }
    try {
        PaymentResponse response = paymentProcessor.charge(request);
        redis.opsForValue().set(key, json.write(response), Duration.ofHours(24));
        return response;
    } catch (RuntimeException e) {
        redis.delete(key);           // lỗi trước khi trừ tiền: cho phép thử lại
        throw e;
    }
}
```

Điểm cần cân nhắc: nếu instance chết sau khi trừ tiền nhưng trước khi lưu kết quả, key ở trạng thái `PROCESSING` tới 24 giờ và client nhận 409 mãi. Với thanh toán, nguồn sự thật nên là bảng idempotency trong database cùng transaction với giao dịch; Redis đóng vai lớp chặn nhanh phía trước. Khoá có TTL bằng thời gian client được phép thử lại.

### 4.3 `WATCH` với `SessionCallback`

Thẻ quà tặng ít tranh chấp (mỗi thẻ thường chỉ một người dùng), logic kiểm tra phức tạp (thẻ hết hạn, giới hạn mỗi đơn) nằm ở Java, nên ShopNow dùng `WATCH`:

```java
public boolean redeem(String cardId, long amount) {
    String key = "giftcard:" + cardId;
    for (int attempt = 0; attempt < 5; attempt++) {
        List<Object> result = redis.execute(new SessionCallback<List<Object>>() {
            @Override
            @SuppressWarnings("unchecked")
            public List<Object> execute(RedisOperations ops) {
                ops.watch(key);                                         // cùng một kết nối cho cả khối
                long balance = Long.parseLong((String) ops.opsForValue().get(key));
                if (balance < amount) { ops.unwatch(); return List.of(false); }
                ops.multi();
                ops.opsForValue().decrement(key, amount);
                return ops.exec();                                      // rỗng hoặc null nếu key đã bị đổi
            }
        });
        if (result != null && !result.isEmpty()) return !Boolean.FALSE.equals(result.get(0));
    }
    throw new ConcurrentModificationException("Thẻ " + cardId + " đang bị sửa liên tục");
}
```

`SessionCallback` bảo đảm `WATCH`, `GET`, `MULTI`, `EXEC` đi trên cùng một kết nối (với Lettuce, Spring lấy kết nối riêng cho callback). Giới hạn 5 lần thử để không lặp vô hạn khi tranh chấp cao. Nếu thẻ trở thành key nóng, viết lại bằng Lua.

### 4.4 Bộ đếm có thời hạn trong một bước

Bộ đếm số lần nhập sai OTP cần `INCR` và đặt TTL ở lần đầu. Hai lệnh riêng có khe hở: ứng dụng chết sau `INCR` thì key không bao giờ hết hạn, người dùng bị khoá mãi. Script gộp:

```lua
-- KEYS[1] = auth:otp-attempts:{phone}   ARGV[1] = TTL giây   ARGV[2] = số lần tối đa
local n = redis.call('INCR', KEYS[1])
if n == 1 then
  redis.call('EXPIRE', KEYS[1], ARGV[1])
end
if n > tonumber(ARGV[2]) then
  return -1                       -- đã vượt giới hạn
end
return n
```

Trên Redis 7.0+, `EXPIRE key ttl NX` (chỉ đặt nếu chưa có TTL) gửi chung một pipeline với `INCR` cũng đủ cho trường hợp đơn giản; script vẫn cần khi phải trả về quyết định dựa trên giá trị.

### 4.5 Đưa script vào quy trình deploy

ShopNow giữ script trong `src/main/resources/redis/*.lua`, kèm test. Với Functions, CI nạp thư viện trước khi deploy ứng dụng:

```bash
# Nạp hoặc thay thư viện shopnow (Redis 7.0+)
redis-cli -h "$REDIS_HOST" --user deployer --pass "$REDIS_PASSWORD" \
  -x FUNCTION LOAD REPLACE < redis/shopnow_lib.lua
redis-cli FUNCTION LIST LIBRARYNAME shopnow
```

`REPLACE` cho phép cập nhật phiên bản mới; ứng dụng cũ vẫn gọi được nếu tên và chữ ký hàm giữ nguyên, nên thay đổi không tương thích phải đặt tên hàm mới (`reserve_v2`).

### 4.6 Test tính nguyên tử

Test đồng thời trên Redis thật (Testcontainers) là cách duy nhất chứng minh không bán vượt:

```java
@Test
void never_oversells_under_concurrency() throws Exception {
    redis.opsForValue().set("stock:{sku-7}", "100");
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<ReserveResult>> results = IntStream.range(0, 5_000)
            .mapToObj(i -> pool.submit(() -> reservation.reserve("sku-7", i, 1)))
            .toList();
        long ok = 0;
        for (Future<ReserveResult> f : results) if (f.get().isReserved()) ok++;
        assertThat(ok).isEqualTo(100);
    }
    assertThat(redis.opsForValue().get("stock:{sku-7}")).isEqualTo("0");
}
```

5.000 người dùng tranh 100 suất: đúng 100 người giữ chỗ được, tồn kho về 0, không âm. Chạy cùng test với phiên bản `GET` rồi `DECR` để thấy nó thất bại: đó là bằng chứng tốt nhất cho buổi review.

### 4.7 Ghi cache có điều kiện theo version

Bài 2.2 mô tả khe hở của cache-aside: request đọc chậm ghi lại bản cũ sau khi cache đã bị xoá. Cách đóng khe hở chặt nhất là **so sánh version ngay trên Redis**. Bảng `product` có cột `version` tăng mỗi lần sửa. Cache lưu hash gồm `v` (version) và `data` (JSON). Khi đổi giá, thay vì xoá key, đường ghi đặt một "dấu mộ" chỉ chứa version mới trong 60 giây; đường đọc chỉ được ghi khi version của mình **lớn hơn hoặc bằng** version đang có.

```lua
-- KEYS[1] = catalog:product:{1001}
-- ARGV[1] = version đọc được từ database   ARGV[2] = JSON   ARGV[3] = TTL giây
local current = tonumber(redis.call('HGET', KEYS[1], 'v') or '-1')
local incoming = tonumber(ARGV[1])
if incoming < current then
  return 0                                  -- bản này cũ hơn thứ đang có: bỏ qua
end
if incoming == current and redis.call('HEXISTS', KEYS[1], 'data') == 1 then
  return 0                                  -- đã có đúng bản này
end
redis.call('HSET', KEYS[1], 'v', incoming, 'data', ARGV[2])
redis.call('EXPIRE', KEYS[1], ARGV[3])
return 1
```

Đường ghi sau commit gọi `HSET catalog:product:{1001} v <version mới>` rồi `HDEL ... data` và `EXPIRE ... 60` (gộp trong một `MULTI`/`EXEC` hoặc một script nhỏ khác). Đường đọc khi thấy hash chỉ có `v` mà không có `data` thì coi như miss, đọc database và gọi script trên với version vừa đọc. Request đọc chậm mang version cũ (ví dụ 7) sẽ bị từ chối vì dấu mộ đã ghi version 8.

Cái giá: mọi truy vấn nạp cache phải đọc thêm cột `version`, value cache thành hash thay vì chuỗi, và cần test kỹ cả trường hợp key không tồn tại (`current = -1`). ShopNow chỉ dùng cách này cho giá và tồn kho hiển thị; dữ liệu mô tả sản phẩm vẫn dùng xoá hai lần đơn giản hơn. Kiểm chứng bằng chính test dừng thread đọc ở bài 2.2: với script này, giá cũ không bao giờ được ghi vào cache, kể cả khi không có lần xoá thứ hai.

## 5. Bẫy thường gặp và sự cố

### 5.1 Bán vượt do kiểm tra rồi trừ bằng hai lệnh

- **Triệu chứng:** tồn kho trong Redis âm sau đợt sale; số đơn giữ chỗ lớn hơn số hàng.
- **Nguyên nhân:** check-then-act với `GET` rồi `DECR`.
- **Phát hiện:** `GET stock:*` âm; log thấy nhiều request đọc cùng giá trị trong cùng mili giây.
- **Khắc phục:** huỷ các suất vượt theo thứ tự thời gian, liên hệ khách.
- **Phòng ngừa:** Lua hoặc `DECR` rồi kiểm tra kết quả âm thì `INCR` hoàn lại; test đồng thời như mục 4.6.

### 5.2 Tưởng `EXEC` rollback khi một lệnh lỗi

- **Triệu chứng:** sau một lần lỗi `WRONGTYPE`, bộ đếm đơn hàng đã tăng nhưng danh sách đơn không có đơn mới; dữ liệu lệch nhau.
- **Nguyên nhân:** code giả định transaction Redis là tất cả hoặc không gì; lỗi khi chạy chỉ làm hỏng lệnh đó.
- **Phát hiện:** kiểm tra từng phần tử trong mảng kết quả của `EXEC`; phần tử lỗi là exception.
- **Khắc phục:** script dọn dữ liệu lệch.
- **Phòng ngừa:** kiểm tra kiểu và điều kiện trước; dùng Lua với mọi kiểm tra đứng trước lệnh ghi; không dùng một key cho nhiều kiểu.

### 5.3 Script vòng lặp làm Redis trả `BUSY`

- **Triệu chứng:** mọi service nhận lỗi `BUSY Redis is busy running a script`; `SCRIPT KILL` trả `UNKILLABLE`.
- **Nguyên nhân:** script dọn hàng đợi hẹn giờ lặp qua `ZRANGEBYSCORE` không giới hạn, gặp 3 triệu phần tử tồn đọng sau một sự cố; script đã ghi nên không dừng được.
- **Phát hiện:** log Redis ghi script chạy lâu; `SLOWLOG` sau đó thấy `EVALSHA` hàng chục giây.
- **Khắc phục:** chờ script xong, hoặc `SHUTDOWN NOSAVE` và chấp nhận mất dữ liệu từ lần lưu cuối (failover nếu có replica).
- **Phòng ngừa:** mọi vòng lặp trong script có giới hạn (`LIMIT 0 100`); test với dữ liệu tồn đọng lớn.

### 5.4 `NOSCRIPT` sau failover

- **Triệu chứng:** ngay sau failover, một service gọi Redis bằng client tự viết báo lỗi `NOSCRIPT No matching script` cho mọi lần giữ chỗ.
- **Nguyên nhân:** client chỉ dùng `EVALSHA`, script cache của master mới không có script đó.
- **Phát hiện:** lỗi `NOSCRIPT` trùng thời điểm `+switch-master` trong log Sentinel.
- **Khắc phục:** gọi `SCRIPT LOAD` trên master mới.
- **Phòng ngừa:** bắt `NOSCRIPT` và gửi lại bằng `EVAL` (Spring làm sẵn), hoặc dùng Functions.

### 5.5 `CROSSSLOT` khi chuyển sang Cluster

- **Triệu chứng:** sau khi chuyển từ Redis đơn sang Cluster, script giữ chỗ báo lỗi `CROSSSLOT Keys in request don't hash to the same slot`.
- **Nguyên nhân:** `stock:sku-7` và `holds:sku-7` nằm ở hai slot khác nhau.
- **Phát hiện:** `CLUSTER KEYSLOT stock:sku-7` và `CLUSTER KEYSLOT holds:sku-7` trả hai số khác.
- **Khắc phục:** đổi tên key có hash tag `{sku-7}`, di chuyển dữ liệu.
- **Phòng ngừa:** đặt hash tag ngay từ đầu cho nhóm key dùng chung trong script; chạy test trên Redis Cluster trong CI (bài 3.2).

## 6. Trade-off, so sánh và khi nào không dùng

| Tình huống | Chọn | Tránh |
|---|---|---|
| Ghi nếu chưa có, đếm, đọc rồi xoá | Lệnh đơn có điều kiện | Lua cho việc một lệnh làm được |
| Nhiều lệnh ghi cùng xảy ra, không điều kiện | `MULTI`/`EXEC` | Giả định có rollback |
| Điều kiện phức tạp ở Java, ít tranh chấp | `WATCH` | Key nóng (thử lại liên tục) |
| Kiểm tra rồi ghi trên key nóng | Lua | Script không giới hạn vòng lặp |
| Logic dùng chung nhiều ứng dụng | Functions | Khi không kiểm soát được quy trình nạp |
| Nguyên tử cùng với database | Thiết kế bù trừ, outbox | Tin rằng Redis và database commit cùng nhau |

## 7. Góc phỏng vấn

:::interview "`MULTI`/`EXEC` có phải transaction ACID không? `WATCH` dùng để làm gì?"
Không. `MULTI`/`EXEC` bảo đảm các lệnh chạy liền, không client nào chen vào (cô lập), nhưng không rollback: lỗi khi chạy chỉ làm hỏng lệnh đó, lệnh khác vẫn giữ; lỗi cú pháp khi xếp hàng thì cả khối bị huỷ. Không đọc được kết quả giữa chừng. Độ bền phụ thuộc cấu hình persistence. `WATCH` là optimistic locking: theo dõi key, nếu bị sửa trước `EXEC` thì transaction bị huỷ và client thử lại; hợp với key ít tranh chấp.
:::

:::interview "Lua script bảo đảm nguyên tử thế nào? Rủi ro khi script chạy lâu và khi dùng trong Cluster?"
Script chạy trọn trên luồng chính, không lệnh nào khác xen vào, và đọc được kết quả `redis.call` để quyết định ghi, nên giải được check-then-act. Lỗi giữa chừng không rollback phần đã ghi. Script dài chặn mọi client; quá `busy-reply-threshold` Redis trả `BUSY`, script đã ghi thì không `SCRIPT KILL` được. Trong Cluster mọi key phải truyền qua `KEYS` và cùng slot (hash tag), nếu không lỗi `CROSSSLOT`. Script cache không bền nên phải xử lý `NOSCRIPT`.
:::

## Key takeaways

- Mỗi lệnh Redis nguyên tử, nhưng đọc rồi ghi bằng hai lệnh thì không; thử lệnh có điều kiện (`SET NX`, `INCR`, `GETDEL`) trước.
- `MULTI`/`EXEC` chạy liền nhưng không rollback và không đọc được kết quả giữa chừng.
- `WATCH` là optimistic locking, hợp với key ít tranh chấp; key nóng dùng Lua.
- Lua: kiểm tra mọi điều kiện trước lệnh ghi đầu tiên, giới hạn vòng lặp, truyền key qua `KEYS` với hash tag.
- Script cache không bền: xử lý `NOSCRIPT`, hoặc dùng Redis Functions được replicate.
