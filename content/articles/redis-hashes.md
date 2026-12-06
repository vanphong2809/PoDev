---
id: art-redis-hashes
slug: redis-hashes
title: "Hash trong Redis: object nhiều trường, HINCRBY, TTL theo trường và encoding"
summary: "Kiểu Hash của Redis đi sâu: lưu object theo trường, cập nhật và đếm từng trường nguyên tử, TTL cho từng trường từ Redis 7.4, HGETDEL và HSETEX của Redis 8, encoding listpack và hashtable, so sánh bộ nhớ với JSON."
topic: redis
subtopic: "Nền tảng"
level: basic
readTimeMin: 26
tags: [redis, hash, hincrby, field-ttl, listpack, data-modeling]
updatedAt: 2026-12-05
relatedQuestions: [q-redis-41, q-redis-42]
relatedArticles: [redis-data-structures, redis-strings-counters, redis-json-query-engine]
---

Khi cần lưu một object có nhiều trường (giỏ hàng, hồ sơ khách, trạng thái một đơn), cách đầu tiên nhiều người nghĩ tới là serialize thành JSON và `SET` vào một key. Cách đó chạy được, cho tới khi hai request cùng sửa hai trường khác nhau và một bên ghi đè mất thay đổi của bên kia. **Hash** của Redis lưu object theo từng trường: mỗi trường đọc, ghi, đếm được riêng, nguyên tử, không phải đọc cả object. Từ Redis 7.4, mỗi trường còn có thể có thời hạn riêng, và Redis 8 thêm các lệnh đọc kèm xoá hoặc đặt hạn theo trường. Bài này đi qua Hash với các bài toán của ShopNow, mọi hành vi đã chạy thử trên Redis 8.2.

## 1. Tổng quan: Hash là gì và khi nào dùng

Mục này trả lời: Hash lưu dữ liệu thế nào, nó giải quyết vấn đề gì mà JSON trong String không giải quyết được, và khi nào không nên dùng.

### 1.1 Vấn đề cần giải quyết

**ShopNow** dùng Redis cho giỏ hàng, hồ sơ rút gọn của khách và mã xác thực. Một quý có các vấn đề sau:

- **Sản phẩm biến mất khỏi giỏ.** Giỏ hàng lưu thành JSON trong `cart:901`. Khách mở hai tab, thêm hai sản phẩm gần như cùng lúc; mỗi request đọc giỏ cũ, thêm một món, ghi lại; món của request đến trước bị ghi đè.
- **Sản phẩm số lượng 0 vẫn hiện trong giỏ.** Giảm số lượng bằng `HINCRBY` tới 0, trường vẫn còn với giá trị `0`.
- **Mã xác thực của các kênh hết hạn cùng lúc.** OTP qua SMS và qua email của một khách lưu chung một Hash; Hash chỉ có TTL cho cả key nên hai mã không thể có thời hạn khác nhau. Đội phải tách thành nhiều key.
- **Đọc cả hồ sơ chỉ để lấy tên.** `HGETALL customer:901` trả 40 trường, trong khi trang chỉ cần 2.
- **Một Hash bỗng tốn gấp mấy lần bộ nhớ.** Một trường ghi chú dài hơn 64 byte làm cả Hash đổi cách lưu.
- **Không biết nên chọn Hash hay JSON hay mỗi trường một key** cho hồ sơ khách.

### 1.2 Hash là gì

**Hash** là một key chứa một bảng các cặp **trường** (field) – **giá trị** (value), cả hai đều là chuỗi byte. Hình dung như một object phẳng, một tầng:

```text
 key: customer:901
   ├─ name    → "Nguyễn Văn An"
   ├─ email   → "an@shopnow.vn"
   ├─ tier    → "gold"
   └─ points  → "1250"          (chuỗi số: HINCRBY được)
```

Các lệnh làm việc trên **từng trường**, nên đọc hay sửa một trường không cần chạm tới trường khác:

| Nhóm | Lệnh |
|---|---|
| Ghi | `HSET key f1 v1 f2 v2 ...`, `HSETNX`, `HSETEX` (Redis 8.0) |
| Đọc | `HGET`, `HMGET`, `HGETALL`, `HKEYS`, `HVALS`, `HLEN`, `HEXISTS`, `HSTRLEN` |
| Đếm | `HINCRBY`, `HINCRBYFLOAT` |
| Xoá | `HDEL`, `HGETDEL` (Redis 8.0) |
| Duyệt | `HSCAN`, `HRANDFIELD` |
| Thời hạn theo trường | `HEXPIRE`, `HPEXPIRE`, `HTTL`, `HPERSIST` (Redis 7.4), `HGETEX` (Redis 8.0) |

Hash **không lồng nhau**: giá trị của trường chỉ là chuỗi, không thể là Hash khác hay danh sách. Dữ liệu lồng nhau cần JSON (bài [JSON và Query Engine](redis-json-query-engine)) hoặc tách thành nhiều key.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một tờ phiếu thông tin khách hàng có nhiều ô (tên, email, hạng, điểm). JSON trong String giống như phiếu được ép plastic: muốn sửa một ô phải lấy phiếu ra, xé lớp plastic, sửa, ép lại; hai người cùng sửa thì người ép sau đè lên. Hash giống như phiếu có các ô viết bằng bút chì: ai sửa ô nào thì tẩy ô đó, không đụng ô khác, và ô "điểm" có sẵn bộ đếm để cộng thẳng. Từ Redis 7.4, từng ô còn có thể có "hạn sử dụng" riêng, tự xoá khi hết hạn.

Phép so sánh đúng ở chỗ: sửa từng ô độc lập, không ghi đè ô khác. Nó thiếu một điểm: tờ phiếu chỉ có một tầng ô, không có ô nào chứa cả một tờ phiếu khác.

**Vị trí trong hệ thống.**

```text
 cart-service                           Redis
 ┌────────────────────────────┐        ┌──────────────────────────────────────────────┐
 │ thêm sản phẩm  HINCRBY      │──────▶ │ cart:901         sku-1001 → 3                 │
 │ xem giỏ        HGETALL      │        │                  sku-2002 → 1    (listpack)   │
 │ bỏ sản phẩm    HDEL         │        │ customer:901     name, email, tier, points    │
 ├────────────────────────────┤        │ verify:901       sms → 111  (TTL trường 300 s)│
 │ auth-service                │──────▶ │                  email → 222 (TTL trường 900 s)│
 │ tạo mã theo kênh HSETEX     │        │ TTL của key: áp cho cả Hash                   │
 │ dùng mã         HGETDEL     │        │ TTL của trường: từ Redis 7.4                  │
 └────────────────────────────┘        └──────────────────────────────────────────────┘
```

### 1.3 Dùng để làm gì

- **Object phẳng cập nhật từng trường**: hồ sơ rút gọn, cấu hình của một tính năng, trạng thái một job.
- **Giỏ hàng**: trường là mã sản phẩm, giá trị là số lượng, `HINCRBY` để cộng trừ.
- **Nhóm bộ đếm**: lượt xem theo giờ trong ngày (`views:p1001:2026-12-05` với trường là giờ).
- **Nhiều giá trị nhỏ có thời hạn khác nhau cùng thuộc một thực thể** (từ 7.4): mã xác thực theo kênh, cờ tạm thời.
- **Gom key để tiết kiệm bộ nhớ**: nhiều giá trị nhỏ vào một Hash dùng encoding gọn (bài [Thiết kế key](redis-key-design)).

### 1.4 Hash, JSON trong String, hay mỗi trường một key

Đo trên Redis 8.2 với 1.000 hồ sơ khách 4 trường (tên, email, hạng, điểm):

| Cách lưu | Tổng bộ nhớ (theo `MEMORY USAGE`) | Sửa một trường | Đọc cả object |
|---|---|---|---|
| Hash `uh:{id}` | 111.200 byte | `HSET` một trường, nguyên tử | `HGETALL` |
| JSON trong String `uj:{id}` | 127.200 byte | Đọc–sửa–ghi cả chuỗi | `GET` |
| Mỗi trường một key `uf:{id}:{trường}` | 176.000 byte (4.000 key) | `SET` một key | `MGET` 4 key |

Hash vừa gọn nhất vừa cho cập nhật từng trường. JSON trong String hợp khi object luôn được đọc và ghi cả khối, có cấu trúc lồng nhau, hoặc đã có sẵn dạng JSON từ nơi khác.

**Khi nào không dùng Hash:**

- Dữ liệu lồng nhau sâu (đơn hàng có danh sách dòng, mỗi dòng có thuộc tính): JSON phù hợp hơn.
- Cần truy vấn theo giá trị trường ("mọi khách hạng gold"): Hash không có chỉ mục; cần Set làm chỉ mục phụ hoặc Query Engine.
- Một Hash có hàng triệu trường: big key, `HGETALL` hay `DEL` chặn Redis (bài [Hot key và big key](redis-hot-key-big-key)).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Cấu trúc dữ liệu Redis](redis-data-structures), [String và bộ đếm](redis-strings-counters).

- **Mục 2**: thuật ngữ và mô hình tư duy "key có TTL, trường cũng có thể có TTL".
- **Mục 3**: ghi và đọc theo trường, đếm theo trường, TTL theo trường, các lệnh mới của Redis 8, encoding listpack và hashtable, duyệt Hash lớn.
- **Mục 4**: giỏ hàng bằng Hash, mã xác thực theo kênh với TTL theo trường, hồ sơ khách và chọn trường khi đọc, bộ đếm theo giờ, Hash trong Spring Data Redis, kiểm tra encoding.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Field** (trường) | Tên một ô trong Hash | `sku-1001` |
| **Value** | Giá trị của trường, là chuỗi | `"3"` |
| **listpack** | Encoding gọn cho Hash nhỏ: các cặp nằm liền nhau trong một vùng nhớ | Hash ≤ 512 trường, giá trị ≤ 64 byte |
| **hashtable** | Encoding bảng băm cho Hash lớn | Hash 513 trường |
| **hash-max-listpack-entries** | Số trường tối đa để còn listpack | 512 (mặc định) |
| **hash-max-listpack-value** | Độ dài tối đa của trường/giá trị để còn listpack | 64 byte (mặc định) |
| **Field TTL** | Thời hạn của từng trường (Redis 7.4+) | `HEXPIRE k 60 FIELDS 1 sms` |
| **`HSCAN`** | Duyệt Hash theo từng phần, không chặn | `HSCAN k 0 COUNT 100` |

**Mô hình tư duy: thao tác theo trường là nguyên tử; Hash không phải database thu nhỏ.**

```text
 Làm được trong một lệnh (nguyên tử):            Không làm được:
   HSET  cart:901 sku-1001 3                       tìm mọi Hash có tier = gold (không có chỉ mục)
   HINCRBY cart:901 sku-1001 -1                    lồng Hash trong Hash
   HMGET customer:901 name tier                    ràng buộc "số lượng ≥ 0" (cần Lua)
   HEXPIRE verify:901 300 FIELDS 1 sms             xoá trường khi giá trị về 0 tự động
 TTL: của key (EXPIRE) áp cho cả Hash; của trường (HEXPIRE, 7.4+) áp cho từng trường;
      Hash hết trường thì key tự biến mất
```

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: ghi và đọc theo trường, đếm theo trường, TTL theo trường, lệnh mới của Redis 8, encoding, và duyệt Hash lớn.

### 3.1 Ghi và đọc theo trường

`HSET key f1 v1 [f2 v2 ...]` ghi một hoặc nhiều trường, trả về số trường **mới** được thêm (trường đã có thì cập nhật, không tính). Đã thử: `HSET cart:901 sku-1001 2 sku-2002 1` trả `2`.

Đọc:

- `HGET key field`: một trường.
- `HMGET key f1 f2 ...`: nhiều trường, trường không có trả `(nil)` đúng vị trí. Đã thử `HMGET cart:901 sku-1001 sku-9` trả `3`, `(nil)`.
- `HGETALL key`: mọi trường và giá trị. Với Hash nhỏ thì tiện; với Hash lớn là thao tác O(N) chặn Redis.

Hai request cùng `HSET` hai trường khác nhau không ghi đè nhau: đó là cách sửa sự cố "sản phẩm biến mất khỏi giỏ" khi chuyển từ JSON sang Hash. Hai request cùng `HSET` **một** trường thì lệnh đến sau thắng, như mọi phép ghi.

Hash rỗng không tồn tại: xoá trường cuối cùng bằng `HDEL` làm key biến mất, và `HGETALL` trên key không tồn tại trả danh sách rỗng chứ không lỗi.

**Hệ quả thực tế:** đọc đúng những trường cần (`HMGET`), không `HGETALL` theo thói quen; cập nhật từng trường bằng `HSET` thay cho đọc–sửa–ghi.

### 3.2 Đếm theo trường

`HINCRBY key field n` và `HINCRBYFLOAT` cộng vào giá trị của một trường, nguyên tử, như `INCRBY` của String. Trường chưa có được coi là 0.

Một hành vi cần biết, đã thử: `HINCRBY cart:901 sku-1001 -3` khi số lượng đang là 3 trả `0`, và `HGET cart:901 sku-1001` trả `0`: **trường vẫn còn**. Redis không tự xoá trường khi giá trị về 0, và cũng không chặn giá trị âm. Đó là sự cố "sản phẩm số lượng 0 vẫn hiện trong giỏ". Muốn "giảm, và xoá khi ≤ 0" thành một bước nguyên tử, dùng Lua (mục 4.1).

`HINCRBY` trên trường có giá trị không phải số nguyên báo lỗi như `INCR` (`ERR hash value is not an integer`).

**Hệ quả thực tế:** giỏ hàng và nhóm bộ đếm dùng `HINCRBY`; ràng buộc "không âm" và "xoá khi về 0" cần Lua.

### 3.3 TTL theo trường (Redis 7.4)

Trước Redis 7.4, chỉ cả key mới có TTL. Redis 7.4 thêm thời hạn cho **từng trường**:

| Lệnh | Ý nghĩa |
|---|---|
| `HEXPIRE key seconds [NX\|XX\|GT\|LT] FIELDS n f1 ...` | Đặt thời hạn (giây) cho các trường |
| `HPEXPIRE`, `HEXPIREAT`, `HPEXPIREAT` | Theo mili giây, theo thời điểm tuyệt đối |
| `HTTL key FIELDS n f1 ...` | Thời hạn còn lại (giây) của từng trường |
| `HPERSIST key FIELDS n f1 ...` | Bỏ thời hạn của trường |

Đã chạy thử trên Redis 8.2:

```text
HSET verify:901 sms 111 email 222          → 2
HEXPIRE verify:901 60 FIELDS 1 sms         → 1        (1 = đã đặt hạn)
HTTL verify:901 FIELDS 2 sms email         → 60, -1   (email không có hạn)
HPEXPIRE verify:901 50 FIELDS 1 email      → 1
(sau 300 ms)
HGETALL verify:901                         → sms 111  (email đã hết hạn và bị xoá)
```

Mã trả về của `HEXPIRE` cho từng trường: `1` là đặt thành công, `0` là không đặt vì điều kiện `NX/XX/GT/LT` không thoả, `2` là thời hạn bằng 0 hoặc đã qua nên trường bị xoá ngay, `-2` là trường không tồn tại.

Trường hết hạn bị xoá theo cùng cơ chế với key (xoá khi truy cập, và một chu kỳ nền lấy mẫu); khi trường cuối cùng hết hạn, cả key biến mất. Thời hạn của key (`EXPIRE`) và của trường độc lập: key hết hạn thì mọi trường mất theo.

Một hệ quả về tương thích: client và thư viện cũ chưa có lệnh `HEXPIRE`; với Spring Data Redis, cần phiên bản hỗ trợ (3.5 có `hashCommands().hExpire`) hoặc gọi lệnh qua `execute`.

**Hệ quả thực tế:** nhiều giá trị nhỏ cùng thuộc một thực thể mà thời hạn khác nhau giờ ở chung một Hash được; đây là cách sửa sự cố "mã của các kênh hết hạn cùng lúc".

### 3.4 Lệnh mới của Redis 8: HGETDEL, HGETEX, HSETEX

Redis 8.0 thêm các lệnh gộp, tương tự `GETDEL`/`GETEX` của String nhưng theo trường:

- **`HGETDEL key FIELDS n f1 ...`**: đọc và xoá các trường, nguyên tử. Đã thử: `HSET h a 1 b 2`, `HGETDEL h FIELDS 1 a` trả `1`, `HGETALL h` còn `b 2`.
- **`HSETEX key [FNX|FXX] [EX s|PX ms|EXAT|PXAT|KEEPTTL] FIELDS n f1 v1 ...`**: ghi trường kèm thời hạn trong một lệnh. Đã thử: `HSETEX h EX 100 FIELDS 1 c 3` trả `1`, `HTTL h FIELDS 1 c` trả `100`.
- **`HGETEX key [EX ...|PERSIST] FIELDS n f1 ...`**: đọc trường và đổi thời hạn của nó. Đã thử: `HGETEX h PERSIST FIELDS 1 c` trả `3`, sau đó `HTTL` trả `-1`.

Trước Redis 8, `HSET` rồi `HEXPIRE` là hai lệnh (cần pipeline hoặc `MULTI` để gộp); `HSETEX` làm điều đó trong một lệnh, như `SET ... EX` với String. `HGETDEL` cho mã xác thực theo kênh dùng một lần.

**Hệ quả thực tế:** trên Redis 8, ghi trường có hạn bằng `HSETEX`, dùng trường một lần bằng `HGETDEL`; trên phiên bản cũ hơn, gộp bằng `MULTI` hoặc Lua.

### 3.5 Encoding: listpack và hashtable

Redis lưu Hash theo một trong hai cách:

- **listpack**: các cặp trường–giá trị nằm liền nhau trong một khối nhớ, rất gọn nhưng tìm một trường phải duyệt tuần tự (O(N), với N nhỏ thì nhanh).
- **hashtable**: bảng băm, tìm O(1) nhưng tốn bộ nhớ hơn nhiều cho mỗi trường.

Redis dùng listpack khi Hash nhỏ và tự chuyển sang hashtable khi vượt ngưỡng (`hash-max-listpack-entries`, mặc định 512; `hash-max-listpack-value`, mặc định 64 byte). Đã thử trên Redis 8.2:

- Hash 512 trường: `listpack`; thêm trường thứ 513: `hashtable`.
- Hash một trường có giá trị 65 byte: `hashtable` ngay.

Chuyển đổi chỉ đi một chiều: xoá bớt trường không đưa Hash về listpack (tới khi key được tạo lại). Đó là sự cố "một Hash bỗng tốn gấp mấy lần bộ nhớ": một trường ghi chú dài hơn 64 byte chuyển cả Hash sang hashtable.

Khi Hash có TTL theo trường, Redis lưu thêm thông tin thời hạn (encoding listpack có thời hạn hoặc hashtable kèm cấu trúc thời hạn), nên bộ nhớ mỗi trường tăng.

**Hệ quả thực tế:** giữ Hash nhỏ (vài trăm trường, giá trị ngắn) để hưởng listpack; giá trị dài để ở key riêng hoặc JSON; kiểm tra `OBJECT ENCODING` trên dữ liệu thật.

### 3.6 Duyệt Hash lớn

`HGETALL`, `HKEYS`, `HVALS` trên Hash hàng trăm nghìn trường là O(N) và chặn Redis trong lúc chạy. Thay bằng `HSCAN`:

```text
HSCAN views:2026-12-05 0 COUNT 500           → cursor tiếp theo + một phần trường
HSCAN views:2026-12-05 <cursor> COUNT 500    → lặp tới khi cursor = 0
```

Cũng như `SCAN`, `HSCAN` có thể trả một trường nhiều lần, không đảm bảo kích thước mỗi trang, và với Hash listpack thường trả cả Hash trong một lần. `HRANDFIELD key n` lấy ngẫu nhiên n trường (hữu ích để lấy mẫu một Hash lớn).

Sơ đồ dưới đây theo hai tab của cùng một khách thêm sản phẩm vào giỏ, so sánh giỏ JSON với giỏ Hash.

```flow
title: Hai tab thêm sản phẩm vào giỏ: JSON trong String so với Hash
actors: Tab 1, Tab 2, Redis
Tab 1 -> Redis: GET cart:901 (JSON)
Tab 2 -> Redis: GET cart:901 (JSON) | Cả hai đọc cùng bản cũ: {sku-1001: 2}.
Tab 1 -> Redis: SET cart:901 {sku-1001: 2, sku-3003: 1}
Tab 2 -> Redis: SET cart:901 {sku-1001: 2, sku-4004: 1} | Ghi đè: sku-3003 biến mất.
note: Cùng thao tác với Hash
Tab 1 -> Redis: HINCRBY cart:901 sku-3003 1
Tab 2 -> Redis: HINCRBY cart:901 sku-4004 1 | Hai trường khác nhau, không ghi đè nhau.
Redis --> Tab 2: giỏ có sku-1001: 2, sku-3003: 1, sku-4004: 1
```

**Hệ quả thực tế:** không gọi `HGETALL` trên Hash có thể lớn; thiết kế để Hash không lớn tới mức cần duyệt.

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Lệnh đã chạy trên Redis 8.2; code Java dùng Spring Data Redis (`StringRedisTemplate`).

### 4.1 Giỏ hàng bằng Hash

Bối cảnh: sửa sự cố "sản phẩm biến mất khỏi giỏ" và "số lượng 0 vẫn hiện".

Thêm và xem giỏ:

```java
@Service
class CartStore {
    private static final Duration CART_TTL = Duration.ofDays(30);
    private final StringRedisTemplate redis;

    void add(long customerId, String sku, int qty) {
        String key = "cart:" + customerId;
        redis.opsForHash().increment(key, sku, qty);          // HINCRBY: tab khác không bị ghi đè
        redis.expire(key, CART_TTL);                           // gia hạn giỏ sau mỗi thay đổi
    }

    Map<String, Integer> view(long customerId) {
        Map<Object, Object> raw = redis.opsForHash().entries("cart:" + customerId);   // giỏ nhỏ: HGETALL ổn
        Map<String, Integer> cart = new LinkedHashMap<>();
        raw.forEach((k, v) -> cart.put((String) k, Integer.parseInt((String) v)));
        return cart;
    }
}
```

Giảm số lượng và xoá trường khi về 0 trong một bước bằng Lua:

```lua
-- KEYS[1] = cart:901, ARGV[1] = sku, ARGV[2] = số lượng giảm
local n = redis.call('HINCRBY', KEYS[1], ARGV[1], -tonumber(ARGV[2]))
if n <= 0 then
  redis.call('HDEL', KEYS[1], ARGV[1])
  return 0
end
return n
```

```java
private static final RedisScript<Long> DECREASE =
        RedisScript.of(new ClassPathResource("lua/cart-decrease.lua"), Long.class);

long left = redis.execute(DECREASE, List.of("cart:" + customerId), sku, String.valueOf(qty));
```

Giỏ hàng có TTL 30 ngày cho cả key: giỏ bị bỏ lâu tự biến mất. Số lượng không âm và trường không còn khi về 0, kể cả khi hai tab cùng giảm.

### 4.2 Mã xác thực theo kênh với TTL theo trường

Bối cảnh: sửa sự cố "mã của các kênh hết hạn cùng lúc". Mã SMS hạn 5 phút, mã email hạn 15 phút, cùng Hash `verify:901`.

```text
HSETEX verify:901 EX 300 FIELDS 1 sms 482913          # Redis 8.0+: ghi kèm hạn trong một lệnh
HSETEX verify:901 EX 900 FIELDS 1 email 771204
HTTL verify:901 FIELDS 2 sms email                    # → 300, 900
HGETDEL verify:901 FIELDS 1 sms                       # dùng mã SMS một lần
```

Trên Redis 7.4 (có TTL theo trường nhưng chưa có `HSETEX`), gộp hai lệnh trong `MULTI`:

```text
MULTI
HSET verify:901 sms 482913
HEXPIRE verify:901 300 FIELDS 1 sms
EXEC
```

Với Spring Data Redis, khi phiên bản đang dùng chưa có API cho lệnh mới, gọi lệnh thô:

```java
redis.execute((RedisCallback<Object>) c -> c.execute("HSETEX",
        bytes("verify:" + userId), bytes("EX"), bytes("300"),
        bytes("FIELDS"), bytes("1"), bytes("sms"), bytes(code)));
```

Lợi ích so với tách key (`verify:901:sms`, `verify:901:email`): một key cho mọi mã của khách, xoá cả nhóm bằng một `DEL` khi khách đổi số điện thoại, và Hash nhỏ ở listpack nên gọn.

### 4.3 Hồ sơ khách: chỉ đọc trường cần

Bối cảnh: sửa sự cố "đọc cả hồ sơ chỉ để lấy tên".

```java
List<Object> v = redis.opsForHash().multiGet("customer:" + id, List.of("name", "tier"));   // HMGET
String name = (String) v.get(0);
String tier = (String) v.get(1);
```

Hồ sơ Hash cập nhật từng trường khi có sự kiện:

```java
redis.opsForHash().put("customer:" + id, "tier", "gold");             // HSET một trường
redis.opsForHash().increment("customer:" + id, "points", 120);         // HINCRBY điểm
```

Hồ sơ ở Redis là **bản sao đọc nhanh**, nguồn sự thật vẫn là database của customer-service; nó được cập nhật theo sự kiện hoặc nạp lại khi cache trượt (bài [Cache với Redis](redis-caching-patterns)).

### 4.4 Bộ đếm theo giờ gom trong một Hash

Bối cảnh: lượt xem sản phẩm theo giờ để vẽ biểu đồ trong ngày.

```text
HINCRBY views:p1001:2026-12-05 14 1           # trường = giờ
EXPIRE views:p1001:2026-12-05 691200 NX       # giữ 8 ngày
HGETALL views:p1001:2026-12-05                # 24 trường: vẽ biểu đồ
```

So với 24 key String mỗi ngày mỗi sản phẩm, một Hash 24 trường (listpack) tốn ít bộ nhớ hơn nhiều và đọc cả ngày bằng một lệnh. Với 100.000 sản phẩm, đó là 100.000 key thay vì 2,4 triệu key mỗi ngày.

### 4.5 Hash trong Spring Data Redis

Bối cảnh: chọn cách ánh xạ object Java sang Hash.

Ba cách, theo mức kiểm soát:

1. **`opsForHash()` trực tiếp** như mục 4.1–4.3: kiểm soát từng trường, tên trường rõ ràng.
2. **`HashMapper`** (`ObjectHashMapper`, `Jackson2HashMapper`): đổi object thành `Map` rồi `putAll`.

```java
var mapper = new Jackson2HashMapper(false);                      // false: không làm phẳng lồng nhau
redis.opsForHash().putAll("customer:901", mapper.toHash(profile)); // HSET nhiều trường
CustomerProfile p = (CustomerProfile) mapper.fromHash(redis.<String, Object>opsForHash().entries("customer:901"));
```

3. **Repository** (`@RedisHash` + `CrudRepository`): tiện nhưng tạo thêm key chỉ mục (Set chứa id) và có hành vi riêng về TTL; phù hợp với mô hình đơn giản, ít phù hợp khi cần kiểm soát key và bộ nhớ.

Lưu ý serializer: dùng `StringRedisTemplate` (hoặc `RedisTemplate` với `StringRedisSerializer` cho hash key và hash value) để trường và giá trị trong Redis đọc được bằng `redis-cli` và `HINCRBY` được. `JdkSerializationRedisSerializer` mặc định làm giá trị thành byte nhị phân, `HINCRBY` sẽ lỗi (bài [Spring Data Redis](spring-data-redis-basics), mục 5.1).

### 4.6 Kiểm tra encoding và bộ nhớ

Bối cảnh: sửa sự cố "Hash bỗng tốn gấp mấy lần bộ nhớ".

```bash
redis-cli OBJECT ENCODING customer:901       # listpack hay hashtable
redis-cli MEMORY USAGE customer:901
redis-cli HSTRLEN customer:901 note          # trường nào dài
redis-cli CONFIG GET 'hash-max-listpack-*'   # ngưỡng đang dùng
```

Quy ước rút ra: trường văn bản dài (ghi chú, mô tả) không để chung Hash với các trường ngắn; tách sang key riêng hoặc chỉ giữ ở database. Một job lấy mẫu định kỳ (`SCAN` kèm `TYPE hash`, rồi `OBJECT ENCODING`) đếm tỉ lệ Hash `customer:*` ở hashtable; tỉ lệ tăng là có trường dài vừa được thêm vào.

Có thể nâng ngưỡng (`hash-max-listpack-value 128`) để giữ listpack cho giá trị dài hơn, đổi lại thao tác trên Hash đó chậm hơn (duyệt tuần tự). Chỉ làm khi đã đo.


### 4.7 Kiểm chứng bằng test

Bối cảnh: các hành vi của Hash dễ bị đảo ngược khi refactor (đổi về JSON, bỏ Lua). Test tích hợp với `redis:8.2` trong Testcontainers:

```java
@Test
void twoTabsAddingDifferentItemsDoNotOverwrite() throws Exception {
    var pool = Executors.newFixedThreadPool(2);
    pool.invokeAll(List.of(
            () -> { carts.add(901, "sku-3003", 1); return null; },
            () -> { carts.add(901, "sku-4004", 1); return null; }));
    assertThat(carts.view(901)).containsKeys("sku-3003", "sku-4004");
}

@Test
void decreasingToZeroRemovesField() {
    carts.add(901, "sku-1001", 2);
    carts.decrease(901, "sku-1001", 2);
    assertThat(carts.view(901)).doesNotContainKey("sku-1001");
}

@Test
void verificationCodesExpireIndependently() {
    redis.execute((RedisCallback<Object>) c -> c.execute("HSETEX", b("verify:901"), b("EX"), b("300"),
            b("FIELDS"), b("1"), b("sms"), b("111")));
    redis.execute((RedisCallback<Object>) c -> c.execute("HSETEX", b("verify:901"), b("EX"), b("900"),
            b("FIELDS"), b("1"), b("email"), b("222")));
    List<Long> ttl = redis.execute((RedisCallback<List<Long>>) c ->
            c.hashCommands().hTtl(b("verify:901"), b("sms"), b("email")));
    assertThat(ttl.get(0)).isLessThanOrEqualTo(300);
    assertThat(ttl.get(1)).isGreaterThan(300);
}

@Test
void customerProfileStaysListpack() {
    profiles.save(sampleProfileWithLongestRealisticValues());
    // ValueEncoding của Spring Data Redis chưa có hằng số cho listpack: gọi OBJECT ENCODING thô
    String enc = new String((byte[]) redis.execute((RedisCallback<Object>) c ->
            c.execute("OBJECT", b("ENCODING"), b("customer:901"))), StandardCharsets.UTF_8);
    assertThat(enc).isEqualTo("listpack");
}
```

Test cuối dùng hồ sơ mẫu có giá trị dài nhất mà dữ liệu thật có thể có: khi ai đó thêm trường ghi chú dài vào hồ sơ, test đỏ trước khi bộ nhớ production tăng. Test thứ ba cần Redis 8 (`HSETEX`); chạy CI với đúng phiên bản Redis của production để không dùng lệnh mà production chưa có.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đến từ việc coi Hash như một object Java có đủ tính năng.

### 5.1 Lưu object JSON trong String rồi đọc–sửa–ghi

- **Triệu chứng:** thay đổi của một request biến mất khi có request đồng thời; khiếu nại "mất sản phẩm trong giỏ".
- **Nguyên nhân:** đọc cả JSON, sửa, ghi lại là nhiều bước không nguyên tử (mục 3.1).
- **Cách phát hiện:** log hai request cùng key trong vài mili giây; tái hiện bằng hai luồng.
- **Cách sửa:** Hash với `HSET`/`HINCRBY` theo trường; hoặc JSON của Redis với lệnh theo đường dẫn.

### 5.2 Trường về 0 không bị xoá

- **Triệu chứng:** giỏ hiển thị sản phẩm số lượng 0; số trường tăng dần theo thời gian.
- **Nguyên nhân:** `HINCRBY` không xoá trường khi giá trị về 0 và không chặn âm (mục 3.2).
- **Cách phát hiện:** `HGETALL` thấy giá trị `0` hoặc âm.
- **Cách sửa:** Lua giảm rồi `HDEL` khi ≤ 0 (mục 4.1).

### 5.3 Nghĩ Hash không có TTL theo trường, tách thành nhiều key

- **Triệu chứng:** số key tăng nhiều lần; xoá dữ liệu của một thực thể phải xoá nhiều key.
- **Nguyên nhân:** thiết kế theo giới hạn cũ (trước Redis 7.4) (mục 3.3).
- **Cách phát hiện:** nhiều key cùng tiền tố thực thể chỉ khác hậu tố.
- **Cách sửa:** trên Redis 7.4+, gom vào một Hash với `HEXPIRE`/`HSETEX`; kiểm tra client hỗ trợ lệnh.

### 5.4 Một trường dài đổi encoding cả Hash

- **Triệu chứng:** bộ nhớ của một nhóm key tăng vọt sau khi thêm một trường mới.
- **Nguyên nhân:** giá trị vượt `hash-max-listpack-value` (64 byte) chuyển Hash sang hashtable và không quay lại (mục 3.5).
- **Cách phát hiện:** `OBJECT ENCODING`, `HSTRLEN`, so `MEMORY USAGE` trước và sau.
- **Cách sửa:** trường dài để chỗ khác; tạo lại Hash sau khi bỏ trường dài.

### 5.5 HGETALL trên Hash rất lớn

- **Triệu chứng:** độ trễ Redis tăng vọt định kỳ; `SLOWLOG` có `HGETALL`.
- **Nguyên nhân:** thao tác O(N) trên Hash hàng trăm nghìn trường chặn luồng xử lý (mục 3.6).
- **Cách phát hiện:** `SLOWLOG GET`, `redis-cli --bigkeys` hoặc `--memkeys`.
- **Cách sửa:** `HSCAN`, `HMGET` trường cần; chia Hash lớn thành nhiều Hash nhỏ.

:::pitfall Dùng HINCRBYFLOAT cho số dư tiền trong Hash
Như với String, cộng dồn số thực cho tiền sinh sai số và khó đối soát. Trường số dư lưu số nguyên đơn vị nhỏ nhất và dùng `HINCRBY`; mọi thay đổi số dư thật vẫn phải đi qua database có giao dịch, Redis chỉ giữ bản sao để đọc nhanh.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi dùng Hash.

**Cách lưu một object (đo trên 1.000 hồ sơ 4 trường):**

| | Hash | JSON trong String | Mỗi trường một key |
|---|---|---|---|
| Bộ nhớ | 111 KB | 127 KB | 176 KB |
| Sửa một trường | Nguyên tử | Đọc–sửa–ghi | Nguyên tử |
| Lồng nhau | Không | Có | Không |
| TTL khác nhau theo trường | Có (7.4+) | Không | Có |
| Truy vấn theo giá trị | Không | Không | Không |

**Lệnh theo phiên bản:**

| Việc | Redis < 7.4 | Redis 7.4 | Redis 8.0+ |
|---|---|---|---|
| Trường có hạn riêng | Tách key | `HSET` + `HEXPIRE` | `HSETEX` |
| Đọc rồi xoá trường | `MULTI` / Lua | `MULTI` / Lua | `HGETDEL` |
| Đọc rồi gia hạn trường | Không | `HGET` + `HEXPIRE` | `HGETEX` |

**Cây quyết định nhanh:**

```text
Lưu một object trong Redis?
├─ Lồng nhau, luôn đọc/ghi cả khối         → JSON (String hoặc kiểu JSON của Redis)
├─ Phẳng, cập nhật/đếm từng trường          → Hash
│    ├─ giữ nhỏ: vài trăm trường, giá trị ≤ 64 byte → listpack
│    ├─ "không âm", "xoá khi về 0"         → Lua
│    ├─ thời hạn khác nhau theo trường      → HEXPIRE (7.4+), HSETEX (8.0+)
│    └─ đọc trường cần bằng HMGET, Hash lớn duyệt bằng HSCAN
├─ Cần tìm theo giá trị trường              → chỉ mục phụ (Set) hoặc Query Engine
└─ Hàng triệu trường trong một Hash          → chia nhỏ (big key)
```

## 7. Góc phỏng vấn

Câu hỏi về Hash thường xuất hiện dưới dạng "lưu object trong Redis thế nào" hoặc "giỏ hàng bằng Redis". Người phỏng vấn muốn thấy bạn biết lợi ích cập nhật theo trường và giới hạn của Hash.

:::interview "Lưu hồ sơ khách hàng hoặc giỏ hàng trong Redis: dùng String JSON hay Hash? Vì sao?"
**Cấu trúc câu trả lời:**

1. Hash cho object phẳng cần cập nhật hoặc đếm từng trường: `HSET`, `HINCRBY` nguyên tử theo trường, hai request sửa hai trường không ghi đè nhau.
2. JSON trong String phải đọc–sửa–ghi cả khối, dễ mất cập nhật khi đồng thời; hợp với object lồng nhau luôn đọc ghi cả khối.
3. Hash nhỏ dùng encoding listpack nên gọn (đo được 111 KB so với 127 KB cho JSON và 176 KB cho mỗi trường một key, với 1.000 hồ sơ).
4. Giới hạn: không lồng nhau, không truy vấn theo giá trị, `HINCRBY` không xoá trường về 0 hay chặn âm (cần Lua).

**Điểm cộng:** TTL theo trường từ Redis 7.4 và `HSETEX`/`HGETDEL` từ Redis 8; ngưỡng listpack 512 trường và 64 byte, chuyển một chiều; `HMGET` thay `HGETALL`; `HSCAN` cho Hash lớn.

**Câu trả lời bị trừ điểm:** "Hash nhanh hơn String" mà không nêu lý do hay giới hạn.
:::

:::interview "Mã OTP qua SMS hạn 5 phút, qua email hạn 15 phút, cùng một người dùng. Lưu thế nào?"
**Trả lời:** từ Redis 7.4, một Hash `verify:<user>` với hai trường, mỗi trường thời hạn riêng: `HSETEX verify:901 EX 300 FIELDS 1 sms <mã>` và `EX 900` cho email (Redis 8.0+; trên 7.4 dùng `HSET` rồi `HEXPIRE` trong `MULTI`). Dùng mã bằng `HGETDEL` để chỉ một request nhận được. Trước 7.4 phải tách thành hai key String vì chỉ cả key mới có TTL. Kiểm tra client đang dùng có hỗ trợ lệnh mới, nếu không thì gọi lệnh thô.

**Câu trả lời bị trừ điểm:** "đặt EXPIRE cho Hash bằng thời hạn ngắn hơn".
:::

## Key takeaways

- Hash lưu object phẳng theo trường; `HSET`, `HINCRBY` nguyên tử theo trường nên request đồng thời không ghi đè nhau.
- `HINCRBY` không xoá trường khi về 0 và không chặn âm; dùng Lua cho "giảm rồi xoá khi ≤ 0".
- Từ Redis 7.4 mỗi trường có TTL riêng (`HEXPIRE`); Redis 8 thêm `HSETEX`, `HGETDEL`, `HGETEX`.
- Hash nhỏ dùng listpack (≤ 512 trường, giá trị ≤ 64 byte), vượt ngưỡng chuyển hashtable một chiều và tốn bộ nhớ hơn.
- Đọc trường cần bằng `HMGET`; Hash lớn duyệt bằng `HSCAN`; dữ liệu lồng nhau hoặc cần truy vấn dùng JSON hay chỉ mục.
