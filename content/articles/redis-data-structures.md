---
id: art-redis-data-structures
slug: redis-data-structures
title: "Cấu trúc dữ liệu Redis: chọn đúng kiểu cho từng bài toán"
summary: "String, Hash, List, Set, Sorted Set, Bitmap, HyperLogLog, Geo và Stream: mỗi kiểu giải bài toán nào của ShopNow, lệnh nào O(1), lệnh nào O(N) nguy hiểm, và các sự cố do chọn sai kiểu dữ liệu."
topic: redis
subtopic: "Nền tảng"
level: basic
readTimeMin: 22
tags: [redis, data-structures, hash, sorted-set, hyperloglog, geo, bitmap]
updatedAt: 2026-11-13
relatedQuestions: [q-redis-01, q-redis-10]
relatedArticles: [redis-fundamentals, spring-data-redis-basics, redis-performance-internals, redis-real-world-problems, redis-memory-eviction, redis-pubsub-streams, system-design-probabilistic-structures, redis-strings-counters, redis-hashes, redis-lists-sets, redis-sorted-sets, redis-bitmaps-hyperloglog, redis-json-query-engine]
---

Redis không chỉ là một cái map từ chuỗi sang chuỗi. Mỗi value có kiểu riêng với bộ lệnh riêng, và chọn đúng kiểu quyết định code ngắn hay dài, đếm đúng hay sai, tốn 12 KB hay 500 MB. Bài này đi qua từng kiểu dữ liệu với một bài toán của ShopNow, kèm những lệnh tưởng vô hại nhưng có thể làm Redis đứng hình.

## 1. Tổng quan: cấu trúc dữ liệu Redis là gì và tại sao cần

Mục này giải thích vì sao Redis có nhiều kiểu dữ liệu, thay vì chỉ lưu chuỗi như Memcached.

### 1.1 Vấn đề cần giải quyết

Phiên bản đầu của giỏ hàng ShopNow lưu cả giỏ thành một chuỗi JSON trong key `cart:user:42`. Thêm một sản phẩm nghĩa là: đọc chuỗi, parse JSON, thêm phần tử, serialize, ghi lại. Khi khách mở hai tab và bấm "thêm vào giỏ" gần như cùng lúc, hai request cùng đọc bản cũ, mỗi bên thêm một món rồi ghi đè, kết quả giỏ hàng chỉ còn một món. Mỗi tháng có vài trăm khiếu nại "sản phẩm biến mất khỏi giỏ".

Cùng thời gian, bảng xếp hạng "bán chạy hôm nay" được tính bằng truy vấn `GROUP BY` trên bảng đơn hàng mỗi 5 phút, vừa chậm vừa tốn tải database, và luôn trễ 5 phút. Đội marketing muốn đếm số khách truy cập duy nhất mỗi ngày; cách lưu mọi user id vào một danh sách rồi đếm tốn hàng trăm MB.

Cả ba vấn đề có chung gốc: dùng chuỗi cho thứ có cấu trúc, buộc ứng dụng tự đọc, sửa, ghi lại, vừa chậm vừa không nguyên tử.

### 1.2 Cấu trúc dữ liệu Redis là gì

Mỗi key trong Redis gắn với **một value có kiểu**: string, hash, list, set, sorted set, cùng vài kiểu đặc biệt (bitmap, HyperLogLog, geo, stream). Mỗi kiểu có bộ lệnh thao tác **trực tiếp trên server**, ví dụ `HINCRBY` tăng một trường trong hash mà không phải đọc cả hash về ứng dụng.

Hình dung Redis như một **tủ đồ nghề**: string là cái hộp đựng một thứ, hash là hộp có ngăn dán nhãn, list là ống xếp hàng có hai đầu, set là túi không trùng lặp, sorted set là bảng thi đấu luôn tự xếp theo điểm. Bạn không mở từng hộp ra để sửa; bạn nói với người giữ tủ "tăng ngăn số 7 thêm 1" và người đó làm ngay tại chỗ.

### 1.3 Dùng để làm gì

- **Hash** cho giỏ hàng: mỗi sản phẩm một trường, sửa từng trường độc lập.
- **Sorted set** cho bảng xếp hạng bán chạy cập nhật theo thời gian thực.
- **HyperLogLog** đếm khách truy cập duy nhất với 12 KB mỗi ngày.
- **List** cho "sản phẩm vừa xem" giới hạn 20 phần tử.
- **Geo** tìm cửa hàng gần khách nhất trong bán kính 5 km.

### 1.4 Vì sao chọn cấu trúc dữ liệu Redis (và khi nào không)

| Cách | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Chuỗi JSON trong một key | Đơn giản, đọc một lần được cả object | Sửa một phần phải đọc ghi cả khối, không nguyên tử | Object đọc nguyên khối, hiếm khi sửa (cache) |
| Kiểu dữ liệu chuyên dụng | Sửa tại chỗ, nguyên tử, tiết kiệm bộ nhớ | Phải học lệnh, khó thấy cả object | Dữ liệu được sửa từng phần, đếm, xếp hạng |
| Bảng trong database | Truy vấn linh hoạt, bền vững | Chậm với cập nhật tần suất cao | Nguồn sự thật, báo cáo |

Khi nào **không** cần cấu trúc chuyên dụng: dữ liệu chỉ để cache nguyên khối (trang sản phẩm) thì string JSON là đủ; khi cần lọc theo nhiều tiêu chí hay JOIN thì đó là việc của database.

### 1.5 Bài viết này đi qua những gì

- Bảng thuật ngữ và các kiểu dữ liệu.
- Cơ chế từng kiểu: lệnh chính, độ phức tạp, giới hạn.
- Thực hành: giỏ hàng, bảng xếp hạng, sản phẩm vừa xem, khách truy cập duy nhất, cửa hàng gần nhất.
- Bốn sự cố do chọn sai kiểu hoặc dùng sai lệnh.

Đọc xong, bạn chọn được kiểu dữ liệu cho một bài toán và biết lệnh nào không được gọi trên tập dữ liệu lớn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| String | Chuỗi byte tối đa 512 MB; cũng dùng làm số nguyên để đếm | `INCR stats:orders` |
| Hash | Bảng field → value bên trong một key | `HSET cart:user:42 sku-7 2` |
| List | Danh sách có thứ tự, thêm bớt nhanh ở hai đầu | `LPUSH`, `RPOP` |
| Set | Tập phần tử không trùng, không thứ tự | `SADD product:1001:tags ao-thun` |
| Sorted set (ZSet) | Tập không trùng, mỗi phần tử có điểm số, luôn sắp theo điểm | `ZINCRBY lb:2026-11-13 1 sku-7` |
| Bitmap | Dãy bit trên một string, đánh dấu có/không theo vị trí | `SETBIT active:2026-11-13 42 1` |
| HyperLogLog | Cấu trúc xác suất đếm số phần tử khác nhau, sai số khoảng 0,81% | `PFADD`, `PFCOUNT` |
| Geo | Toạ độ lưu trong sorted set, tìm theo bán kính | `GEOSEARCH` |
| Stream | Log chỉ ghi thêm, có consumer group (bài 2.5) | `XADD` |
| `WRONGTYPE` | Lỗi khi dùng lệnh của kiểu này trên key kiểu khác | `HGET` trên key string |

Mô hình tư duy: **một key, một kiểu, một bộ lệnh**. Kiểu được quyết định bởi lệnh đầu tiên tạo ra key, và không đổi được trừ khi xoá key. Lệnh `TYPE key` cho biết kiểu hiện tại.

## 3. Cơ chế hoạt động

Mục này đi qua từng kiểu: dữ liệu được tổ chức thế nào, lệnh nào rẻ, lệnh nào đắt.

### 3.1 Một key, một kiểu, và độ phức tạp của lệnh

Khi bạn gọi `HSET cart:user:42 sku-7 2` lần đầu, các bước là:

1. Redis tìm `cart:user:42` trong bảng băm chính; chưa có thì tạo value kiểu hash rỗng.
2. Ghi field `sku-7` = `2` vào hash.
3. Lần sau gọi `GET cart:user:42` (lệnh của string) thì Redis trả lỗi `WRONGTYPE Operation against a key holding the wrong kind of value`.

Mỗi lệnh có độ phức tạp ghi trong tài liệu. Quy tắc đơn giản: lệnh trên **một phần tử** (`HGET`, `SADD`, `ZINCRBY`) là O(1) hoặc O(log N), an toàn; lệnh trả về **toàn bộ** cấu trúc (`HGETALL`, `SMEMBERS`, `LRANGE 0 -1`, `ZRANGE 0 -1`) là O(N), chỉ an toàn khi cấu trúc nhỏ.

Bên trong, cấu trúc nhỏ được lưu dạng nén (**listpack**, từ Redis 7.0 thay cho ziplist; tập toàn số nguyên dùng **intset**) để tiết kiệm bộ nhớ; vượt ngưỡng (ví dụ hash quá 128 field hoặc có value dài quá 64 byte theo mặc định `hash-max-listpack-entries`, `hash-max-listpack-value`) thì Redis chuyển sang bảng băm thật. Bài bộ nhớ (3.3) đi sâu phần này.

**Hệ quả thực tế:** trước khi dùng một lệnh trên production, tra độ phức tạp của nó và tự hỏi "N lớn nhất có thể là bao nhiêu sau một năm?".

### 3.2 String: giá trị, bộ đếm và bitmap

String là kiểu cơ bản nhất, dùng cho ba việc:

- **Giá trị nguyên khối:** cache JSON, token. `SET`, `GET`, `MGET` (lấy nhiều key một lần), `SET ... NX` (chỉ ghi nếu chưa có).
- **Bộ đếm:** `INCR`, `INCRBY`, `DECR` diễn giải string là số nguyên 64-bit và cộng ngay trên server, nguyên tử. 20 instance cùng `INCR stats:orders:2026-11-13` vẫn ra đúng tổng.
- **Bitmap:** `SETBIT key offset 1` bật bit thứ `offset`; `BITCOUNT` đếm số bit bật. Với user id liên tục, đánh dấu "người dùng 42 đăng nhập hôm nay" chỉ tốn 1 bit mỗi user: 10 triệu user là khoảng 1,2 MB.

**Hệ quả thực tế:** bộ đếm là chỗ Redis vượt trội database; nhưng đếm "duy nhất" (mỗi người tính một lần) cần Set, bitmap hoặc HyperLogLog, không phải `INCR`.

### 3.3 Hash: object có nhiều trường

Hash lưu nhiều cặp field → value trong một key. Lệnh chính: `HSET`, `HGET`, `HINCRBY`, `HDEL`, `HLEN`, `HGETALL` (O(N)).

Ưu thế so với chuỗi JSON là **sửa từng trường độc lập và nguyên tử**. Sơ đồ dưới so sánh hai cách lưu giỏ hàng khi khách bấm "thêm" ở hai tab cùng lúc:

```flow
title: Hai tab cùng thêm sản phẩm: chuỗi JSON mất dữ liệu, Hash thì không
actors: Tab 1, Tab 2, Redis
Tab 1 -> Redis: GET cart:user:42 | Nhận {"sku-1":1}.
Tab 2 -> Redis: GET cart:user:42 | Cũng nhận {"sku-1":1}, trước khi Tab 1 ghi.
Tab 1 -> Redis: SET cart:user:42 {"sku-1":1,"sku-7":1} | Thêm sku-7 vào bản đã đọc.
Tab 2 -> Redis: SET cart:user:42 {"sku-1":1,"sku-9":1} | Ghi đè: sku-7 biến mất.
note: Với Hash, mỗi tab gửi một lệnh sửa đúng trường của mình
Tab 1 -> Redis: HINCRBY cart:user:42 sku-7 1 | Cộng trên server, không đọc trước.
Tab 2 -> Redis: HINCRBY cart:user:42 sku-9 1 | Không đụng tới sku-7.
Redis --> Tab 2: giỏ có sku-1, sku-7, sku-9 | Cả hai thao tác đều được giữ.
```

Giới hạn của hash: TTL đặt cho **cả key**, không cho từng field (Redis 7.4 bổ sung `HEXPIRE` cho từng field, chưa có trên Redis 7.2 hay Valkey 7.2). Hash cũng không lồng được (field không thể là một hash khác).

**Hệ quả thực tế:** object được sửa từng phần (giỏ hàng, hồ sơ, bộ đếm theo nhiều chiều) nên là hash; object chỉ đọc nguyên khối có thể là string JSON.

### 3.4 List: hàng đợi và danh sách giới hạn

List là danh sách liên kết các khối listpack (quicklist): thêm, lấy ở hai đầu là O(1) (`LPUSH`, `RPUSH`, `LPOP`, `RPOP`), truy cập giữa danh sách là O(N) (`LINDEX`, `LRANGE`). Hai mẫu hay dùng:

- **Danh sách giới hạn:** `LPUSH` rồi `LTRIM key 0 19` giữ đúng 20 phần tử mới nhất, dùng cho "sản phẩm vừa xem".
- **Hàng đợi đơn giản:** producer `LPUSH`, consumer `BRPOP` (chờ có phần tử, có timeout). Hạn chế: phần tử đã lấy ra mà consumer chết là mất; `LMOVE` (Redis 6.2) chuyển phần tử sang một list "đang xử lý" để giảm rủi ro, còn bài toán hàng đợi tin cậy đầy đủ dùng Stream (bài 2.5).

**Hệ quả thực tế:** list hợp với dữ liệu xem theo thứ tự thời gian và luôn giới hạn độ dài; list không giới hạn cộng `LRANGE 0 -1` là công thức của sự cố.

### 3.5 Set và Sorted set

**Set** giữ phần tử không trùng: `SADD`, `SREM`, `SISMEMBER` (O(1)), `SCARD` (đếm, O(1)), phép tập hợp `SINTER`, `SUNION`, `SDIFF` (chi phí theo kích thước tập). Dùng cho thẻ sản phẩm, danh sách id đã xử lý, quan hệ "ai theo dõi ai" quy mô nhỏ.

**Sorted set** gắn mỗi phần tử với một **điểm số** kiểu số thực và luôn giữ thứ tự theo điểm. Bên trong là skiplist kết hợp bảng băm (dạng listpack khi nhỏ). Lệnh chính: `ZADD`, `ZINCRBY` (O(log N)), `ZRANGE ... REV` / `ZREVRANGE` lấy top K (O(log N + K)), `ZRANK` lấy hạng, `ZRANGEBYSCORE` lấy theo khoảng điểm.

Sơ đồ dưới cho thấy bảng xếp hạng bán chạy cập nhật theo từng đơn hàng, không còn truy vấn `GROUP BY`:

```flow
title: Bảng xếp hạng bán chạy cập nhật theo từng đơn
actors: Service đơn hàng, Redis, Trang chủ
Service đơn hàng -> Redis: ZINCRBY lb:sold:2026-11-13 2 sku-7 | Đơn mới có 2 sản phẩm sku-7.
Service đơn hàng -> Redis: ZINCRBY lb:sold:2026-11-13 1 sku-3 | Mỗi đơn là vài lệnh O(log N).
Redis -> Redis: skiplist tự đặt lại vị trí sku-7 và sku-3 | Không cần sắp xếp lại cả bảng.
Trang chủ -> Redis: ZRANGE lb:sold:2026-11-13 0 9 REV WITHSCORES | Lấy top 10 theo điểm giảm dần.
Redis --> Trang chủ: sku-7 152 / sku-3 140 / ... | Dữ liệu tính tới đơn mới nhất.
note: Key theo ngày có TTL vài ngày; bảng tuần tạo bằng ZUNIONSTORE từ 7 key ngày
```

**Hệ quả thực tế:** mọi bài toán "top K theo điểm", "lấy các phần tử có thời điểm nhỏ hơn bây giờ" (hàng đợi hẹn giờ, bài 3.4) đều nghĩ tới sorted set trước.

### 3.6 HyperLogLog, Geo và các kiểu khác

- **HyperLogLog:** `PFADD key phần-tử`, `PFCOUNT key`. Ước lượng số phần tử khác nhau với sai số chuẩn khoảng 0,81%, mỗi key tối đa khoảng 12 KB bất kể bao nhiêu phần tử. Không liệt kê lại được phần tử và không kiểm tra được "phần tử X đã có chưa".
- **Geo:** `GEOADD key kinh-độ vĩ-độ tên`, `GEOSEARCH key FROMLONLAT ... BYRADIUS 5 km ASC COUNT 10` (Redis 6.2+). Bên trong là sorted set với điểm là geohash, nên `ZREM` dùng được để xoá.
- **Stream:** log chỉ ghi thêm, có consumer group và xác nhận; bài 2.5.
- **JSON, Bloom filter:** có sẵn trong Redis 8 (trước đó qua Redis Stack); không có trong Redis 7.x thuần hay Valkey 7.2 nếu không cài module.

**Hệ quả thực tế:** khi chỉ cần con số xấp xỉ ("khoảng 1,2 triệu khách hôm nay"), HyperLogLog rẻ hơn Set hàng nghìn lần; khi cần chính xác hoặc cần biết từng người, dùng Set hoặc bitmap.

## 4. Sử dụng trong thực tế

Mục này hiện thực các bài toán ShopNow bằng `redis-cli` và Spring Data Redis (`StringRedisTemplate`, cấu hình ở bài 1.3).

### 4.1 Giỏ hàng bằng Hash

Đoạn code dưới thay giỏ hàng chuỗi JSON bằng Hash. Để ý `increment` gọi `HINCRBY` trên server và `expire` gia hạn giỏ mỗi lần sửa.

```java
@Service
public class CartService {
    private static final Duration CART_TTL = Duration.ofDays(30);
    private final StringRedisTemplate redis;

    public CartService(StringRedisTemplate redis) { this.redis = redis; }

    public void addItem(long userId, String sku, int qty) {
        String key = "cart:user:" + userId;
        redis.opsForHash().increment(key, sku, qty);   // HINCRBY, nguyên tử
        redis.expire(key, CART_TTL);                    // giỏ sống 30 ngày từ lần sửa cuối
    }

    public void removeItem(long userId, String sku) {
        redis.opsForHash().delete("cart:user:" + userId, sku);   // HDEL
    }

    public Map<String, Long> items(long userId) {
        Map<Object, Object> raw = redis.opsForHash().entries("cart:user:" + userId); // HGETALL
        Map<String, Long> result = new LinkedHashMap<>();
        raw.forEach((sku, qty) -> result.put((String) sku, Long.parseLong((String) qty)));
        return result;
    }
}
```

Điểm quyết định: `HGETALL` an toàn ở đây vì giỏ hàng bị giới hạn (ShopNow giới hạn 100 dòng mỗi giỏ ở tầng nghiệp vụ). Số lượng âm sau khi trừ cần kiểm tra ở nghiệp vụ hoặc gộp bằng Lua (bài 2.3). Kiểm chứng: test mở hai thread cùng `addItem` 1.000 lần với hai sku khác nhau, cuối cùng giỏ phải có đủ cả hai với đúng số lượng.

### 4.2 Bảng xếp hạng theo ngày và theo tuần

Khi đơn hàng được thanh toán, service đơn hàng cộng điểm; trang chủ đọc top 10. Phiên `redis-cli` dưới cho thấy cả vòng đời key:

```bash
ZINCRBY lb:sold:2026-11-13 2 sku-7
ZINCRBY lb:sold:2026-11-13 1 sku-3
EXPIRE  lb:sold:2026-11-13 691200            # giữ 8 ngày để tính bảng tuần
ZRANGE  lb:sold:2026-11-13 0 9 REV WITHSCORES
ZREVRANK lb:sold:2026-11-13 sku-3            # hạng của sku-3 (0 là đầu bảng)

# Bảng tuần: cộng điểm của 7 ngày vào key mới, TTL 1 giờ
ZUNIONSTORE lb:sold:week:2026-W46 7 lb:sold:2026-11-07 lb:sold:2026-11-08 \
  lb:sold:2026-11-09 lb:sold:2026-11-10 lb:sold:2026-11-11 lb:sold:2026-11-12 lb:sold:2026-11-13
EXPIRE lb:sold:week:2026-W46 3600
```

Vì sao key theo ngày thay vì một key tổng: mỗi ngày bắt đầu từ 0 mà không phải xoá; dữ liệu cũ tự hết hạn; bảng tuần là phép hợp có thể tính lại bất cứ lúc nào. `ZUNIONSTORE` là O(N) theo tổng số phần tử nên chạy định kỳ (mỗi giờ), không chạy theo mỗi request. Cần lưu ý: điểm trong Redis không thay thế số liệu doanh thu ở database; nếu Redis mất dữ liệu, bảng xếp hạng có thể dựng lại từ bảng đơn hàng.

### 4.3 Sản phẩm vừa xem

Mỗi lần khách mở trang sản phẩm, ứng dụng ghi vào list giới hạn 20 phần tử, bỏ phần tử trùng:

```java
public void recordView(long userId, long productId) {
    String key = "recent:user:" + userId;
    String id = Long.toString(productId);
    redis.executePipelined((RedisCallback<Object>) conn -> {
        byte[] k = key.getBytes(StandardCharsets.UTF_8);
        byte[] v = id.getBytes(StandardCharsets.UTF_8);
        conn.listCommands().lRem(k, 0, v);          // bỏ lần xem cũ của cùng sản phẩm
        conn.listCommands().lPush(k, v);            // đưa lên đầu
        conn.listCommands().lTrim(k, 0, 19);        // giữ 20 phần tử
        conn.keyCommands().expire(k, 2_592_000);    // 30 ngày
        return null;
    });
}
```

Bốn lệnh được gửi trong một **pipeline** (một round trip, bài 2.1). Chúng không nguyên tử như một khối, nhưng ở bài toán này một khoảnh khắc list thiếu hoặc thừa một phần tử là chấp nhận được. `LREM` là O(N) nhưng N luôn ≤ 20 nhờ `LTRIM`. Kiểm chứng: `LRANGE recent:user:42 0 -1` trả tối đa 20 id, không trùng.

### 4.4 Đếm khách truy cập duy nhất

Đội marketing cần "số khách duy nhất mỗi ngày" và "trong 7 ngày". So sánh ba cách với 2 triệu khách mỗi ngày (số liệu minh hoạ):

| Cách | Bộ nhớ mỗi ngày | Chính xác | Biết từng người |
|---|---|---|---|
| Set chứa user id | Khoảng 100 MB trở lên | Đúng tuyệt đối | Có |
| Bitmap theo user id liên tục | Khoảng 1,2 MB với id tới 10 triệu | Đúng tuyệt đối | Có |
| HyperLogLog | Khoảng 12 KB | Sai số khoảng 0,81% | Không |

Code dùng HyperLogLog, gộp 7 ngày bằng `PFCOUNT` nhiều key (Redis tự hợp nhất tạm):

```java
public void trackVisit(String visitorId, LocalDate day) {
    String key = "stats:uv:" + day;
    redis.opsForHyperLogLog().add(key, visitorId);   // PFADD
    redis.expire(key, Duration.ofDays(35));
}

public long uniqueVisitors(LocalDate from, LocalDate to) {
    String[] keys = from.datesUntil(to.plusDays(1)).map(d -> "stats:uv:" + d).toArray(String[]::new);
    return redis.opsForHyperLogLog().size(keys);    // PFCOUNT k1 k2 ... k7
}
```

Lựa chọn HyperLogLog ở đây vì báo cáo marketing chấp nhận sai số dưới 1%, và cần cho cả khách chưa đăng nhập (id là chuỗi cookie, không phải số liên tục nên bitmap không dùng được).

### 4.5 Cửa hàng gần nhất

ShopNow có 300 cửa hàng nhận hàng. Khi nạp danh sách cửa hàng, ứng dụng ghi toạ độ; khi khách chọn "nhận tại cửa hàng", tìm 5 cửa hàng gần nhất trong 5 km:

```bash
GEOADD geo:stores 106.7009 10.7769 store:q1 106.6297 10.8231 store:tanbinh
GEOSEARCH geo:stores FROMLONLAT 106.6950 10.7800 BYRADIUS 5 km ASC COUNT 5 WITHDIST
1) 1) "store:q1"
   2) "0.7385"
```

Thứ tự tham số là **kinh độ trước, vĩ độ sau**, ngược với thói quen ghi "vĩ độ, kinh độ" trên bản đồ; nhầm thứ tự là lỗi hay gặp nhất với Geo. Khoảng cách là xấp xỉ trên mặt cầu, đủ cho bài toán "gần nhất", không thay cho tính quãng đường đi thật.

### 4.6 Chọn kiểu bằng câu hỏi

Khi gặp bài toán mới, đội ShopNow trả lời lần lượt:

1. Có đọc nguyên khối và hiếm khi sửa không? Có thì **string JSON**.
2. Có sửa từng trường độc lập không? Có thì **hash**.
3. Có cần thứ tự theo thời gian và giới hạn độ dài không? Có thì **list** với `LTRIM`.
4. Có cần thứ tự theo điểm hoặc theo thời điểm không? Có thì **sorted set**.
5. Chỉ cần "có hay không, không trùng"? **Set**; nếu id là số liên tục và tập rất lớn, **bitmap**.
6. Chỉ cần con số xấp xỉ của số phần tử khác nhau? **HyperLogLog**.

## 5. Bẫy thường gặp và sự cố

### 5.1 Giỏ hàng JSON mất sản phẩm

- **Triệu chứng:** khách khiếu nại sản phẩm biến mất khỏi giỏ, thường sau khi thêm nhanh nhiều món hoặc mở nhiều tab.
- **Nguyên nhân:** đọc, sửa, ghi lại cả chuỗi JSON; hai request xen kẽ ghi đè nhau (mục 3.3).
- **Phát hiện:** log ứng dụng ghi hai lần "thêm vào giỏ" cách nhau vài ms cho cùng user, kết quả cuối thiếu một món.
- **Khắc phục:** chuyển sang Hash với `HINCRBY`; giai đoạn chuyển tiếp đọc key cũ và chuyển sang key mới khi người dùng mở giỏ.
- **Phòng ngừa:** quy tắc review: không "đọc rồi ghi lại" value có cấu trúc trong Redis; dùng lệnh sửa tại chỗ hoặc Lua.

### 5.2 `SMEMBERS` trên tập 3 triệu phần tử

- **Triệu chứng:** cứ vài phút độ trễ Redis tăng lên hàng trăm ms, nhiều service timeout cùng lúc.
- **Nguyên nhân:** một API quản trị gọi `SMEMBERS campaign:42:participants` để hiển thị số người tham gia; tập đã lên 3 triệu phần tử, lệnh vừa chặn event loop vừa đẩy hàng trăm MB qua mạng.
- **Phát hiện:** `SLOWLOG GET` thấy `SMEMBERS`; `redis-cli --bigkeys` thấy key set lớn nhất.
- **Khắc phục:** đổi sang `SCARD` để đếm; nếu cần liệt kê thì `SSCAN` theo trang.
- **Phòng ngừa:** không gọi lệnh trả toàn bộ cấu trúc trên tập không giới hạn; ACL chặn `KEYS` và cảnh báo khi `--bigkeys` thấy cấu trúc vượt ngưỡng (bài 4.1).

### 5.3 Đếm khách duy nhất bằng Set ngốn bộ nhớ

- **Triệu chứng:** bộ nhớ Redis tăng 3 GB mỗi tháng; eviction bắt đầu xoá cache sản phẩm.
- **Nguyên nhân:** mỗi ngày một Set chứa visitor id (chuỗi 36 ký tự) không có TTL, giữ từ đầu năm.
- **Phát hiện:** `MEMORY USAGE stats:uv:2026-10-01` thấy hàng chục MB mỗi key; `INFO keyspace` thấy số key không có TTL tăng.
- **Khắc phục:** tính `SCARD` cho các ngày cũ, lưu kết quả vào database, xoá Set cũ bằng `UNLINK`.
- **Phòng ngừa:** HyperLogLog khi chỉ cần con số; luôn đặt TTL cho key theo ngày.

### 5.4 Hàng đợi List mất việc khi worker chết

- **Triệu chứng:** một số email xác nhận đơn hàng không bao giờ được gửi, không có log lỗi.
- **Nguyên nhân:** worker `BRPOP` lấy job khỏi list rồi bị kill khi deploy trước khi gửi xong; job đã rời khỏi Redis nên không ai làm lại.
- **Phát hiện:** đối chiếu số job đẩy vào và số email gửi thành công; thời điểm thiếu trùng với deploy.
- **Khắc phục:** gửi lại email cho các đơn trong khoảng thời gian bị ảnh hưởng (dựa trên database).
- **Phòng ngừa:** dùng `LMOVE` sang list "đang xử lý" và job dọn dẹp trả lại việc treo, hoặc dùng Stream với consumer group và `XACK` (bài 2.5).

## 6. Trade-off, so sánh và khi nào không dùng

| Bài toán | Kiểu nên dùng | Không nên |
|---|---|---|
| Cache object nguyên khối | String JSON | Hash với hàng trăm field chỉ để đọc cả khối |
| Object sửa từng phần | Hash | String JSON đọc rồi ghi lại |
| Mới nhất N phần tử | List + `LTRIM` | List không giới hạn |
| Xếp hạng, hẹn giờ | Sorted set | Sắp xếp ở ứng dụng mỗi request |
| Đếm duy nhất xấp xỉ | HyperLogLog | Set không TTL |
| Hàng đợi cần tin cậy | Stream (hoặc Kafka) | List với `RPOP` |

Khi nào không dùng cấu trúc Redis: dữ liệu cần truy vấn nhiều chiều (lọc sản phẩm theo giá, màu, kích cỡ) là việc của database hoặc công cụ tìm kiếm; dữ liệu là nguồn sự thật (số lượng tồn kho chính thức) cần database dù Redis giữ bản sao để đọc nhanh.

## 7. Góc phỏng vấn

:::interview "Redis có những cấu trúc dữ liệu nào và dùng cho bài toán gì?"
String (cache, bộ đếm `INCR`, bitmap), Hash (object sửa từng trường như giỏ hàng), List (danh sách mới nhất với `LTRIM`, hàng đợi đơn giản), Set (thẻ, tập id không trùng), Sorted set (bảng xếp hạng, hàng đợi hẹn giờ theo điểm thời gian), HyperLogLog (đếm duy nhất xấp xỉ 12 KB), Geo (tìm theo bán kính), Stream (log có consumer group). Câu trả lời tốt nêu độ phức tạp: lệnh trên một phần tử rẻ, lệnh trả toàn bộ cấu trúc là O(N). Bị trừ điểm: chỉ liệt kê tên kiểu mà không gắn bài toán.
:::

:::interview "Làm bảng xếp hạng, đếm lượt xem, giỏ hàng bằng Redis: chọn cấu trúc nào?"
Bảng xếp hạng: sorted set với `ZINCRBY` khi có sự kiện và `ZRANGE ... REV` lấy top K, key theo ngày có TTL, bảng tuần bằng `ZUNIONSTORE`. Lượt xem: `INCR` theo sản phẩm, gộp ghi về database định kỳ; lượt xem duy nhất dùng HyperLogLog. Giỏ hàng: hash mỗi sản phẩm một field, `HINCRBY` nguyên tử, TTL cho cả giỏ. Nêu được vì sao không dùng chuỗi JSON (ghi đè khi đồng thời) là điểm cộng.
:::

## Key takeaways

- Mỗi key có một kiểu và một bộ lệnh; sửa tại chỗ trên server thay vì đọc, sửa, ghi lại ở ứng dụng.
- Hash cho object sửa từng phần, sorted set cho xếp hạng và hẹn giờ, List + `LTRIM` cho N mới nhất.
- HyperLogLog đếm duy nhất xấp xỉ trong khoảng 12 KB; cần chính xác thì Set hoặc bitmap.
- Lệnh trả toàn bộ cấu trúc (`HGETALL`, `SMEMBERS`, `LRANGE 0 -1`) chỉ an toàn khi cấu trúc được giới hạn kích thước.
- List làm hàng đợi có thể mất việc khi worker chết; cần tin cậy thì dùng Stream với `XACK`.
