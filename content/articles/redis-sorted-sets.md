---
id: art-redis-sorted-sets
slug: redis-sorted-sets
title: "Sorted set trong Redis: bảng xếp hạng, cửa sổ trượt, hàng đợi hẹn giờ, điểm hoà"
summary: "Sorted set của Redis đi sâu: điểm và thứ tự khi bằng điểm, ZADD với NX, XX, GT, LT, truy vấn theo hạng và theo điểm, gộp bảng xếp hạng, cửa sổ trượt, hàng đợi hẹn giờ, độ chính xác của điểm và encoding."
topic: redis
subtopic: "Nền tảng"
level: basic
readTimeMin: 26
tags: [redis, sorted-set, leaderboard, sliding-window, zadd, ranking]
updatedAt: 2026-12-05
relatedQuestions: [q-redis-45, q-redis-46]
relatedArticles: [redis-data-structures, distributed-rate-limiter]
---

Sorted set là kiểu dữ liệu "đáng tiền" nhất của Redis: một tập hợp không trùng, mỗi phần tử có một **điểm** số, luôn được giữ theo thứ tự điểm. Nhờ đó, những bài toán vốn cần một truy vấn `ORDER BY ... LIMIT` trên database (top 10 người chơi, khách hạng thứ mấy, việc nào tới hạn chạy) trở thành một lệnh O(log N) trên Redis. Nhưng sorted set cũng có những chi tiết dễ sai: hai người bằng điểm được xếp theo **tên** chứ không theo ai đạt trước, điểm là số thực 64 bit nên id lớn bị làm tròn, và `ZADD` mặc định ghi đè điểm cao bằng điểm thấp. Bài này đi qua sorted set với các bài toán của ShopNow, mọi hành vi đã chạy thử trên Redis 8.2.

## 1. Tổng quan: Sorted set là gì và dùng vào việc gì

Mục này trả lời: sorted set lưu dữ liệu thế nào, những bài toán nào nó giải gọn, và khi nào nên dùng kiểu khác.

### 1.1 Vấn đề cần giải quyết

**ShopNow** dùng sorted set cho bảng xếp hạng điểm thưởng, giới hạn tần suất và hàng đợi hẹn giờ. Những vấn đề đã gặp:

- **Bảng xếp hạng điểm thưởng tính bằng SQL** `ORDER BY points DESC LIMIT 10` trên bảng 5 triệu khách, chạy mỗi lần ai đó mở trang: database quá tải giờ cao điểm.
- **Hai khách bằng điểm, người đạt sau đứng trên.** Khách khiếu nại vì đạt 120 điểm trước nhưng xếp dưới người đạt sau. Nguyên nhân: Redis xếp người bằng điểm theo thứ tự chữ cái của id.
- **Điểm cao nhất bị ghi đè bằng điểm thấp.** Trò chơi khuyến mãi lưu "điểm cao nhất" bằng `ZADD`; lần chơi kém sau đó ghi đè điểm cũ.
- **Id đơn hàng lớn bị sai một đơn vị.** Hàng đợi dùng id (số 17 chữ số) làm điểm; một số id bị làm tròn.
- **Giới hạn tần suất cửa sổ cố định cho qua gấp đôi** quanh ranh giới phút.
- **Bảng xếp hạng tuần tính bằng cách tải 7 bảng ngày về ứng dụng** rồi cộng.

### 1.2 Sorted set là gì

**Sorted set** (ZSET) là một tập hợp các phần tử chuỗi **không trùng**, mỗi phần tử gắn một **điểm** (score) là số thực dấu phẩy động 64 bit. Redis luôn giữ các phần tử theo thứ tự **điểm tăng dần**; các phần tử **bằng điểm** xếp theo **thứ tự từ điển** (so sánh byte) của chính phần tử.

Bên trong, sorted set lớn dùng hai cấu trúc cùng lúc: một **bảng băm** (phần tử → điểm, tra điểm O(1)) và một **skip list** (giữ thứ tự, tìm theo hạng hoặc theo điểm O(log N)). Sorted set nhỏ dùng listpack gọn hơn.

Các nhóm lệnh:

| Nhóm | Lệnh |
|---|---|
| Ghi | `ZADD` (với `NX`, `XX`, `GT`, `LT`, `CH`, `INCR`), `ZINCRBY`, `ZREM` |
| Đọc theo hạng | `ZRANGE key start stop [REV]`, `ZRANK`, `ZREVRANK` (`WITHSCORE` từ 7.2) |
| Đọc theo điểm | `ZRANGE key min max BYSCORE [LIMIT]`, `ZCOUNT`, `ZSCORE`, `ZMSCORE` |
| Lấy ra | `ZPOPMIN`, `ZPOPMAX`, `BZPOPMIN`, `ZMPOP` |
| Xoá theo khoảng | `ZREMRANGEBYSCORE`, `ZREMRANGEBYRANK` |
| Gộp | `ZUNIONSTORE`, `ZINTERSTORE`, `ZDIFFSTORE` (với `WEIGHTS`, `AGGREGATE`) |

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới bảng thành tích dán trên tường của một câu lạc bộ, luôn được sắp sẵn theo điểm. Thêm người mới hay đổi điểm, tên tự dịch sang đúng chỗ. Hỏi "ai đứng thứ 3", "ai có từ 100 tới 200 điểm", "An đứng thứ mấy" đều trả lời ngay mà không phải sắp lại cả bảng. Hai người bằng điểm được dán theo thứ tự tên trong từ điển, không phải theo ai đạt trước: nếu muốn "ai đạt trước đứng trên", phải ghi điều đó vào chính con số điểm.

Phép so sánh đúng ở chỗ: bảng luôn sắp sẵn, hỏi theo vị trí hay theo khoảng điểm đều nhanh. Nó thiếu một điểm: "điểm" trên bảng Redis là số thực có giới hạn độ chính xác, không phải con số tuỳ ý dài bao nhiêu cũng được.

**Vị trí trong hệ thống.**

```text
 loyalty-service ──ZINCRBY lb:2026-12-05 120 u:901──▶ ┌─ Redis ───────────────────────────────┐
 trang xếp hạng  ──ZRANGE lb:... 0 9 REV WITHSCORES──▶ │ lb:2026-12-05  u:carol 150             │
                 ──ZREVRANK lb:... u:901────────────▶ │               u:bob   120 ┐ bằng điểm:  │
 api-gateway     ──ZADD rl:ip + ZREMRANGEBYSCORE────▶ │               u:alice 120 ┘ theo từ điển│
                                                      │ rl:ip:1.2.3.4  request theo thời điểm  │
 scheduler       ──ZRANGE delayed -inf now BYSCORE──▶ │ delayed        job theo thời điểm chạy │
                                                      └──────────────────────────────────────┘
```

### 1.3 Dùng để làm gì

- **Bảng xếp hạng**: top N, hạng của một người, những người quanh một người.
- **Cửa sổ trượt**: các sự kiện trong N giây gần nhất (giới hạn tần suất, phát hiện bất thường).
- **Hàng đợi hẹn giờ và ưu tiên**: điểm là thời điểm chạy hoặc mức ưu tiên.
- **Danh sách gần đây không trùng**: điểm là thời điểm, thêm lại chỉ cập nhật điểm.
- **Chỉ mục phụ theo số**: sản phẩm theo giá, đơn theo thời gian, để truy vấn theo khoảng.

### 1.4 Sorted set, database hay kiểu khác

| Bài toán | Sorted set | Khi nào chọn khác |
|---|---|---|
| Top N, hạng | `ZRANGE ... REV`, `ZREVRANK`: O(log N + M) | Cần lọc nhiều điều kiện (theo vùng, theo hạng thành viên) → database hoặc search |
| Cửa sổ trượt | Chính xác, mỗi sự kiện một phần tử | Lưu lượng rất lớn mỗi key → token bucket (bài [Rate limiter](distributed-rate-limiter)) |
| Hàng đợi hẹn giờ | `ZRANGE BYSCORE` theo thời điểm | Cần xác nhận, phục hồi, nhiều nhóm → Streams hoặc job scheduler |
| Danh sách gần đây | Không trùng tự nhiên | N rất nhỏ → List cũng được |

**Khi nào không dùng sorted set:** dữ liệu cần là nguồn sự thật bền (điểm thưởng thật nằm ở database, Redis giữ bảng xếp hạng dẫn xuất), một sorted set hàng chục triệu phần tử cập nhật dồn dập trên một key (hot key và big key), hoặc cần sắp theo nhiều tiêu chí cùng lúc.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Cấu trúc dữ liệu Redis](redis-data-structures).

- **Mục 2**: thuật ngữ và mô hình tư duy "thứ tự = (điểm, phần tử)".
- **Mục 3**: điểm và thứ tự khi bằng điểm, các tuỳ chọn của `ZADD`, truy vấn theo hạng và theo điểm, gộp nhiều sorted set, độ chính xác của điểm, encoding và độ phức tạp.
- **Mục 4**: bảng xếp hạng ngày và tuần, phá hoà theo thời gian, điểm cao nhất bằng `GT`, giới hạn tần suất cửa sổ trượt, hàng đợi hẹn giờ, danh sách gần đây.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Score** (điểm) | Số thực 64 bit gắn với phần tử | `120` |
| **Rank** (hạng) | Vị trí từ 0 theo thứ tự tăng (hoặc giảm với `REV`) | `ZREVRANK` = 0 là đứng đầu |
| **Lexicographic** | So sánh byte của chuỗi khi bằng điểm | `u:alice` < `u:bob` |
| **`(`** trước số | Khoảng mở (không gồm biên) | `(120` = lớn hơn 120 |
| **`-inf` / `+inf`** | Âm vô cùng / dương vô cùng | `ZRANGE k -inf 100 BYSCORE` |
| **NX / XX** | Chỉ thêm mới / chỉ cập nhật phần tử đã có | |
| **GT / LT** | Chỉ cập nhật nếu điểm mới lớn hơn / nhỏ hơn | Điểm cao nhất |
| **CH** | Trả số phần tử bị **thay đổi** (thêm mới hoặc đổi điểm) | |
| **skiplist / listpack** | Encoding cho sorted set lớn / nhỏ | Ngưỡng 128 phần tử, 64 byte |

**Mô hình tư duy: thứ tự thật là cặp (điểm, phần tử).**

```text
 ZADD lb 120 u:alice 120 u:bob 150 u:carol 90 u:dan
 Thứ tự tăng:   (90,u:dan) (120,u:alice) (120,u:bob) (150,u:carol)
 Thứ tự giảm (REV): u:carol 150, u:bob 120, u:alice 120, u:dan 90
                    ↑ bằng điểm: REV đảo cả thứ tự từ điển → bob trước alice
 Muốn "ai đạt trước đứng trên" → đưa thời điểm vào điểm (mục 4.2), không dựa vào tên
```

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: thứ tự và điểm hoà, các tuỳ chọn của `ZADD`, truy vấn theo hạng và theo điểm, gộp nhiều sorted set, độ chính xác của điểm, và encoding cùng độ phức tạp.

### 3.1 Thứ tự và điểm hoà

Đã chạy thử trên Redis 8.2:

```text
ZADD lb:2026-12-05 120 u:alice 120 u:bob 150 u:carol 90 u:dan
ZRANGE lb:2026-12-05 0 -1 REV WITHSCORES
  → u:carol 150, u:bob 120, u:alice 120, u:dan 90
ZREVRANK lb:2026-12-05 u:bob             → 1      (đứng thứ 2)
ZRANK lb:2026-12-05 u:carol WITHSCORE    → 3, 150 (hạng tăng dần, kèm điểm; Redis 7.2+)
```

`u:alice` và `u:bob` cùng 120 điểm. Theo thứ tự tăng, `alice` trước `bob` (từ điển); theo `REV`, thứ tự đảo cả phần từ điển, nên `bob` đứng trên `alice`. Không có gì liên quan tới việc ai đạt 120 điểm trước. Đó là sự cố "người đạt sau đứng trên" của ShopNow.

Hạng là chỉ số từ 0: `ZREVRANK` trả 0 cho người đứng đầu. Hiển thị cho người dùng thì cộng 1.

**Hệ quả thực tế:** nếu quy tắc nghiệp vụ phá hoà theo tiêu chí khác (thời điểm đạt, ai đăng ký trước), tiêu chí đó phải nằm trong điểm.

### 3.2 Các tuỳ chọn của ZADD

```text
ZADD key [NX | XX] [GT | LT] [CH] [INCR] score member [score member ...]
```

Đã thử từng tuỳ chọn trên key `best`:

| Lệnh | Trả về | Điểm sau đó | Giải thích |
|---|---|---|---|
| `ZADD best GT 100 u1` (u1 chưa có) | `1` | 100 | `GT` vẫn cho thêm phần tử mới |
| `ZADD best GT 80 u1` | `0` | 100 | 80 không lớn hơn 100: giữ nguyên |
| `ZADD best GT 130 u1` | `0` | 130 | Cập nhật, nhưng không có `CH` nên trả số phần tử **mới** (0) |
| `ZADD best NX 1 u1` | `0` | 130 | `NX`: không đụng phần tử đã có |
| `ZINCRBY best 5 u1` | `135` | 135 | Cộng vào điểm |
| `ZADD best INCR 5 u1` | `140` | 140 | Như `ZINCRBY` |
| `ZADD best GT CH 200 u1` | `1` | 200 | `CH`: đếm cả phần tử đổi điểm |

Ý nghĩa thực tế:

- **`GT`** cho "điểm cao nhất từng đạt": chỉ ghi khi tốt hơn, nguyên tử, không cần đọc trước. Đây là cách sửa sự cố "điểm cao nhất bị ghi đè".
- **`LT`** cho "thời điểm sớm nhất", "giá thấp nhất".
- **`NX`** cho "chỉ ghi lần đầu" (thời điểm khách lần đầu xuất hiện).
- **`XX`** cho "chỉ cập nhật người đã có trong bảng".
- Mặc định (không tuỳ chọn), `ZADD` **ghi đè** điểm bất kể lớn hay nhỏ hơn.

**Hệ quả thực tế:** chọn tuỳ chọn theo quy tắc nghiệp vụ; dùng `CH` khi cần biết có thay đổi hay không.

### 3.3 Truy vấn theo hạng và theo điểm

Từ Redis 6.2, `ZRANGE` thống nhất mọi kiểu truy vấn (các lệnh cũ `ZREVRANGE`, `ZRANGEBYSCORE`, `ZREVRANGEBYSCORE` vẫn chạy):

```text
ZRANGE key start stop [BYSCORE | BYLEX] [REV] [LIMIT offset count] [WITHSCORES]
```

Đã thử:

| Lệnh | Kết quả |
|---|---|
| `ZRANGE lb 0 9 REV WITHSCORES` | Top 10 theo điểm giảm dần |
| `ZRANGE lb 100 +inf BYSCORE LIMIT 0 2 WITHSCORES` | `u:alice 120`, `u:bob 120` (hai người đầu có điểm ≥ 100) |
| `ZRANGE lb (120 +inf BYSCORE` | `u:carol` (điểm **lớn hơn** 120, khoảng mở) |
| `ZCOUNT lb 100 200` | `3` |
| `ZMSCORE lb u:alice u:zz` | `120`, `(nil)` |

Lưu ý với `REV` và `BYSCORE`: khi đảo chiều, tham số đầu là **max**, sau là **min** (`ZRANGE lb +inf 100 BYSCORE REV`).

"Những người quanh tôi" (5 người trên và dưới): lấy hạng bằng `ZREVRANK`, rồi `ZRANGE lb (rank-5) (rank+5) REV`.

**Hệ quả thực tế:** top N và "quanh tôi" là O(log N + M) với M là số phần tử trả về; luôn giới hạn M, không lấy `0 -1` trên sorted set lớn.

### 3.4 Gộp nhiều sorted set

`ZUNIONSTORE dest n k1 k2 ... [WEIGHTS w1 w2 ...] [AGGREGATE SUM|MIN|MAX]` gộp nhiều sorted set vào một, cộng (hoặc lấy min, max) điểm của cùng phần tử, có thể nhân hệ số cho từng nguồn.

Đã thử bảng tuần từ hai bảng ngày:

```text
ZADD lb:2026-12-04 50 u:alice 300 u:erin
ZUNIONSTORE lb:week 2 lb:2026-12-04 lb:2026-12-05 AGGREGATE SUM    → 5 phần tử
ZRANGE lb:week 0 2 REV WITHSCORES
  → u:erin 300, u:alice 170, u:carol 150
```

`u:alice` có 50 (ngày 4) + 120 (ngày 5) = 170. Đây là cách sửa sự cố "tải 7 bảng ngày về ứng dụng rồi cộng": một lệnh trên Redis, kết quả lưu vào key mới (đặt TTL cho nó).

`ZINTERSTORE` giữ phần tử có trong mọi nguồn (khách hoạt động cả 7 ngày); `ZDIFFSTORE` lấy phần tử có ở nguồn đầu mà không có ở các nguồn sau. Từ Redis 6.2 có bản không lưu (`ZUNION`, `ZINTER`, `ZDIFF`) trả kết quả trực tiếp.

Chi phí của `ZUNIONSTORE` là O(N) + O(M log M) với N là tổng phần tử các nguồn: với các bảng ngày vài triệu phần tử, chạy trong job định kỳ (mỗi giờ) thay vì mỗi request.

**Hệ quả thực tế:** bảng tuần, tháng dựng bằng `ZUNIONSTORE` định kỳ từ các bảng ngày; đọc từ kết quả đã dựng.

### 3.5 Độ chính xác của điểm

Điểm là số thực dấu phẩy động 64 bit (IEEE 754 double): biểu diễn chính xác mọi số nguyên tới 2⁵³ = 9.007.199.254.740.992; lớn hơn thì bị làm tròn.

Đã thử: `ZADD prec 9007199254740993 a`, `ZSCORE prec a` trả **9007199254740992**: sai một đơn vị. Số thập phân như `1.1` được lưu gần đúng nhưng Redis in lại đúng `1.1`.

Hệ quả:

- **Không dùng id lớn làm điểm** khi id có thể vượt 2⁵³ (Snowflake id 64 bit vượt rất nhanh). Đó là sự cố "id đơn hàng bị sai một đơn vị". Dùng thời điểm (mili giây epoch, khoảng 1,8 × 10¹² hiện nay, còn xa 2⁵³) hoặc thứ tự khác làm điểm, id để trong phần tử.
- **Điểm ghép** (mục 4.2) phải tính sao cho tổng không vượt 2⁵³.

**Hệ quả thực tế:** điểm là số đo (điểm thưởng, thời gian, giá), không phải định danh; kiểm tra miền giá trị của điểm ghép.

### 3.6 Encoding và độ phức tạp

Đã thử trên Redis 8.2: sorted set nhỏ dùng `listpack`; vượt `zset-max-listpack-entries` (128) hoặc phần tử dài hơn `zset-max-listpack-value` (64 byte) thì chuyển `skiplist` (bảng băm + skip list). Với 129 phần tử, `OBJECT ENCODING` trả `skiplist`.

Độ phức tạp chính:

| Lệnh | Độ phức tạp |
|---|---|
| `ZADD`, `ZINCRBY`, `ZREM`, `ZRANK` | O(log N) |
| `ZSCORE` | O(1) |
| `ZRANGE ... start stop` / `BYSCORE LIMIT` | O(log N + M), M = số phần tử trả về |
| `ZREMRANGEBYSCORE`, `ZREMRANGEBYRANK` | O(log N + M), M = số phần tử bị xoá |
| `ZUNIONSTORE` | O(N) + O(M log M) |

Sơ đồ dưới đây theo một request vào API tìm kiếm qua giới hạn tần suất cửa sổ trượt (mục 4.4).

```flow
title: Giới hạn tần suất cửa sổ trượt 60 giây bằng sorted set
actors: API gateway, Redis
API gateway -> Redis: ZREMRANGEBYSCORE rl:1.2.3.4 -inf now-60000 | Bỏ các request cũ hơn 60 giây.
API gateway -> Redis: ZCARD rl:1.2.3.4
Redis --> API gateway: 99 | Còn 99 request trong 60 giây qua.
API gateway -> Redis: ZADD rl:1.2.3.4 now request-id | Ghi request này với điểm là thời điểm.
API gateway -> Redis: EXPIRE rl:1.2.3.4 60
API gateway --> API gateway: 99 < 100: cho qua
note: Bốn lệnh chạy trong một Lua script để hai request đồng thời không cùng thấy 99 và cùng được cho qua
```

**Hệ quả thực tế:** sorted set nhanh với truy vấn có giới hạn; một key nhận cập nhật quá dồn dập (bảng xếp hạng toàn cầu giờ flash sale) cần chia nhỏ hoặc gom cập nhật.

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Lệnh đã chạy trên Redis 8.2; code Java dùng Spring Data Redis (`StringRedisTemplate`).

### 4.1 Bảng xếp hạng ngày và tuần

Bối cảnh: sửa sự cố "ORDER BY trên bảng 5 triệu khách".

```java
@Service
class Leaderboard {
    private final StringRedisTemplate redis;

    void addPoints(long customerId, long points, LocalDate day) {
        String key = "lb:" + day;
        redis.opsForZSet().incrementScore(key, "u:" + customerId, points);   // ZINCRBY
        redis.expire(key, Duration.ofDays(40));                                // giữ đủ cho bảng tháng
    }

    List<Entry> top10(LocalDate day) {
        var tuples = redis.opsForZSet().reverseRangeWithScores("lb:" + day, 0, 9);   // ZRANGE ... REV WITHSCORES
        List<Entry> out = new ArrayList<>();
        int rank = 1;
        for (var t : tuples) out.add(new Entry(rank++, t.getValue(), t.getScore().longValue()));
        return out;
    }

    Long rankOf(long customerId, LocalDate day) {
        Long r = redis.opsForZSet().reverseRank("lb:" + day, "u:" + customerId);     // ZREVRANK
        return r == null ? null : r + 1;                                               // hiển thị từ 1
    }
}
```

Bảng tuần được dựng mỗi giờ bằng job:

```java
List<String> days = IntStream.range(0, 7).mapToObj(i -> "lb:" + today.minusDays(i)).toList();
redis.opsForZSet().unionAndStore(days.get(0), days.subList(1, 7), "lb:week:" + weekOf(today));   // ZUNIONSTORE
redis.expire("lb:week:" + weekOf(today), Duration.ofDays(8));
```

Bảng xếp hạng là dữ liệu **dẫn xuất**: điểm thật nằm ở database của loyalty-service, mỗi thay đổi điểm phát sự kiện, consumer cập nhật Redis. Mất Redis thì dựng lại từ database.

### 4.2 Phá hoà theo thời điểm đạt điểm

Bối cảnh: sửa sự cố "người đạt sau đứng trên".

Quy tắc: bằng điểm thì ai đạt trước đứng trên. Ghép thời điểm vào điểm:

```text
 điểm_lưu = điểm_thật × 10^k + (T_max − thời_điểm_đạt_giây)
 T_max: một mốc tương lai cố định, ví dụ hết năm 2030 tính bằng giây (khoảng 1,9 × 10^9)
 k = 10 → phần thời gian chiếm 10 chữ số
```

Ví dụ: `alice` đạt 120 điểm lúc `t = 1.000`, `bob` đạt 120 lúc `t = 2.000`: phần thời gian của `alice` lớn hơn, nên `alice` đứng trên theo `REV`. Đã thử dạng rút gọn: `ZADD lbc 120000000001 u:alice 120000000002 u:bob` cho `REV` là `bob`, `alice` (bob có phần phụ lớn hơn); đảo phần phụ theo `T_max − t` là đưa người đạt sớm lên trước.

Kiểm tra miền giá trị: điểm thật tối đa × 10¹⁰ + 10¹⁰ phải nhỏ hơn 2⁵³ ≈ 9 × 10¹⁵, tức điểm thật tối đa khoảng 900.000. Nếu điểm có thể lớn hơn, giảm số chữ số dành cho thời gian (độ phân giải phút thay vì giây) hoặc lưu thời điểm ở Hash riêng và phá hoà ở ứng dụng cho nhóm bằng điểm.

Khi cộng thêm điểm bằng `ZINCRBY`, phần thời gian không tự cập nhật: dùng Lua đọc điểm thật, tính điểm ghép mới với thời điểm hiện tại, rồi `ZADD`.

### 4.3 Điểm cao nhất bằng ZADD GT

Bối cảnh: sửa sự cố "điểm cao nhất bị ghi đè".

```java
// ZADD best:game-1205 GT <điểm> u:<id>: chỉ ghi khi tốt hơn, nguyên tử
redis.execute((RedisCallback<Boolean>) c -> c.zSetCommands().zAdd(
        "best:game-1205".getBytes(StandardCharsets.UTF_8), score,
        ("u:" + customerId).getBytes(StandardCharsets.UTF_8),
        RedisZSetCommands.ZAddArgs.empty().gt()));
```

Không cần đọc điểm cũ, so sánh ở Java rồi ghi (hai bước, không nguyên tử). Tương tự, `LT` cho "giá thấp nhất từng thấy" của một sản phẩm.

### 4.4 Giới hạn tần suất cửa sổ trượt

Bối cảnh: sửa sự cố "cửa sổ cố định cho qua gấp đôi quanh ranh giới phút".

```lua
-- KEYS[1] = rl:<ip>, ARGV[1] = now (ms), ARGV[2] = window (ms), ARGV[3] = limit, ARGV[4] = request id
redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', tonumber(ARGV[1]) - tonumber(ARGV[2]))
local n = redis.call('ZCARD', KEYS[1])
if n >= tonumber(ARGV[3]) then return 0 end
redis.call('ZADD', KEYS[1], ARGV[1], ARGV[4])
redis.call('PEXPIRE', KEYS[1], ARGV[2])
return 1
```

Đã thử phần dọn cửa sổ: bốn request ở `now − 20s`, `now − 40s`, `now − 60s`, `now − 80s`; `ZREMRANGEBYSCORE rl:ip1 -inf <now − 60000>` (biên đóng) xoá 2 (gồm cả request đúng biên 60 giây, vì biên là khoảng đóng), `ZCARD` còn 2.

Hai điểm thiết kế:

- **Phần tử phải duy nhất cho mỗi request** (id request hoặc `now` kèm số ngẫu nhiên): hai request cùng mili giây với phần tử là `now` sẽ chỉ tính một.
- **Mỗi request một phần tử** nên bộ nhớ tỉ lệ với giới hạn: 100 request/phút mỗi IP là tối đa 100 phần tử mỗi key, ổn; 10.000 request/giây mỗi khoá thì quá đắt, khi đó dùng token bucket (bài [Distributed rate limiter](distributed-rate-limiter)).

### 4.5 Hàng đợi hẹn giờ

Bối cảnh: nhắc thanh toán 30 phút sau khi đặt đơn.

```text
ZADD delayed (now + 1800000) remind:5001       # điểm = thời điểm chạy (ms)
ZRANGE delayed -inf <now> BYSCORE LIMIT 0 100  # việc đã tới hạn
ZREM delayed remind:5001                       # nhận việc: chỉ một worker ZREM thành công (trả 1)
```

Nhiều worker cùng quét: worker nào `ZREM` trả `1` mới xử lý việc đó, nên không chạy trùng. Đã thử `ZPOPMIN delayed` trả `job-a` (điểm nhỏ nhất) và xoá luôn: cách gọn khi chỉ một worker, nhưng `ZPOPMIN` lấy cả việc **chưa** tới hạn nếu không kiểm tra điểm. Bản đầy đủ (lấy việc tới hạn và chuyển sang danh sách đang xử lý nguyên tử bằng Lua, phục hồi khi worker chết) nằm ở bài [Bài toán thực tế](redis-real-world-problems), mục 4.5.

### 4.6 Danh sách gần đây không trùng

Bối cảnh: danh sách 100 sản phẩm vừa xem, N lớn hơn mức hợp với List.

```text
ZADD recentz:901 <now> p1001          # xem lại: chỉ cập nhật điểm, không trùng
ZREMRANGEBYRANK recentz:901 0 -101    # giữ 100 phần tử mới nhất (xoá từ cũ nhất)
ZRANGE recentz:901 0 19 REV           # 20 sản phẩm mới nhất
```

`ZREMRANGEBYRANK key 0 -101` xoá mọi phần tử trừ 100 phần tử có điểm lớn nhất. So với List + `LREM` (O(N) mỗi lần thêm), mỗi lần thêm ở đây là O(log N).


### 4.7 Kiểm chứng bằng test

Bối cảnh: các quy tắc xếp hạng (phá hoà, điểm cao nhất) là quy tắc nghiệp vụ, phải có test riêng. Test tích hợp với `redis:8.2`:

```java
@Test
void tieIsBrokenByEarlierAchievement() {
    leaderboard.addPointsAt(902, 120, Instant.parse("2026-12-05T10:00:00Z"));   // bob đạt trước
    leaderboard.addPointsAt(901, 120, Instant.parse("2026-12-05T11:00:00Z"));   // alice đạt sau
    assertThat(leaderboard.top10(LocalDate.parse("2026-12-05")))
            .extracting(Entry::member).startsWith("u:902", "u:901");
}

@Test
void bestScoreNeverDecreases() {
    game.submit(901, 130);
    game.submit(901, 80);
    assertThat(redis.opsForZSet().score("best:game-1205", "u:901")).isEqualTo(130.0);
}

@Test
void slidingWindowAllowsExactlyLimit() {
    long allowed = IntStream.range(0, 150).filter(i -> limiter.allow("1.2.3.4")).count();
    assertThat(allowed).isEqualTo(100);
}

@Test
void weeklyBoardSumsDailyBoards() {
    redis.opsForZSet().add("lb:2026-12-04", "u:alice", 50);
    redis.opsForZSet().add("lb:2026-12-05", "u:alice", 120);
    weekly.rebuild(LocalDate.parse("2026-12-05"));
    assertThat(redis.opsForZSet().score("lb:week:2026-W49", "u:alice")).isEqualTo(170.0);
}
```

Test đầu chọn id có thứ tự từ điển **ngược** với thứ tự thời gian (`u:901` < `u:902` nhưng 902 đạt trước): nếu code quay về `ZINCRBY` thuần, Redis xếp theo tên và test đỏ. Test cửa sổ trượt gọi 150 lần trong cùng một giây và khẳng định đúng 100 lần được cho qua; chạy thêm bản song song (nhiều thread) để bắt lỗi khi bốn lệnh không nằm trong một Lua script.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đến từ việc quên rằng thứ tự là (điểm, phần tử) và điểm là số thực.

### 5.1 Phá hoà theo tên thay vì theo quy tắc nghiệp vụ

- **Triệu chứng:** người bằng điểm bị xếp theo thứ tự chữ cái của id; khiếu nại về thứ hạng.
- **Nguyên nhân:** Redis xếp phần tử bằng điểm theo từ điển (mục 3.1).
- **Cách phát hiện:** test với hai phần tử cùng điểm, id ngược thứ tự thời gian.
- **Cách sửa:** đưa tiêu chí phá hoà vào điểm (mục 4.2) và kiểm tra miền giá trị.

### 5.2 ZADD mặc định ghi đè điểm tốt hơn

- **Triệu chứng:** "điểm cao nhất" giảm sau một lần chơi kém.
- **Nguyên nhân:** `ZADD` không tuỳ chọn ghi đè bất kể lớn nhỏ (mục 3.2).
- **Cách phát hiện:** lịch sử điểm của một người giảm.
- **Cách sửa:** `ZADD ... GT` (hoặc `LT`).

### 5.3 Điểm vượt 2⁵³

- **Triệu chứng:** hai phần tử khác nhau có cùng điểm; điểm đọc lại lệch một vài đơn vị.
- **Nguyên nhân:** điểm là double, số nguyên lớn hơn 2⁵³ bị làm tròn (mục 3.5).
- **Cách phát hiện:** so `ZSCORE` với giá trị đã ghi.
- **Cách sửa:** không dùng id lớn làm điểm; kiểm tra miền giá trị điểm ghép.

### 5.4 Lấy cả sorted set lớn

- **Triệu chứng:** độ trễ Redis tăng vọt khi mở trang xếp hạng đầy đủ; `SLOWLOG` có `ZRANGE ... 0 -1`.
- **Nguyên nhân:** O(log N + M) với M là hàng triệu phần tử (mục 3.3).
- **Cách phát hiện:** `SLOWLOG GET`, `ZCARD` lớn.
- **Cách sửa:** luôn giới hạn (`0 99`, `LIMIT`); phân trang bằng hạng.

### 5.5 Cửa sổ trượt với phần tử không duy nhất

- **Triệu chứng:** giới hạn tần suất cho qua nhiều hơn mức đặt khi request dồn dập.
- **Nguyên nhân:** phần tử là thời điểm mili giây; hai request cùng mili giây ghi đè nhau thành một (mục 4.4).
- **Cách phát hiện:** đếm request thực tế so với `ZCARD`.
- **Cách sửa:** phần tử là id request duy nhất; toàn bộ thao tác trong Lua.

:::pitfall Bảng xếp hạng toàn cầu là hot key
Một sorted set `lb:global` nhận mọi cập nhật điểm của mọi khách nằm trên một shard: giờ flash sale, shard đó 100% CPU trong khi các shard khác rảnh. Chia theo ngày hoặc theo vùng, gom cập nhật theo lô, và dựng bảng tổng hợp định kỳ bằng `ZUNIONSTORE` (bài [Hot key và big key](redis-hot-key-big-key)).
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi dùng sorted set.

**Tuỳ chọn ZADD theo quy tắc:**

| Quy tắc | Tuỳ chọn |
|---|---|
| Luôn ghi đè | (không) |
| Chỉ khi tốt hơn (cao hơn) | `GT` |
| Chỉ khi thấp hơn (sớm hơn, rẻ hơn) | `LT` |
| Chỉ ghi lần đầu | `NX` |
| Chỉ cập nhật phần tử đã có | `XX` |
| Cộng dồn | `ZINCRBY` / `INCR` |

**Giới hạn tần suất:**

| Cách | Chính xác | Bộ nhớ mỗi khoá | Hợp khi |
|---|---|---|---|
| Cửa sổ cố định (String `INCR`) | Cho qua tới 2× quanh ranh giới | 1 key | Giới hạn thô, rẻ |
| Cửa sổ trượt (sorted set) | Chính xác | Tỉ lệ với giới hạn | Giới hạn nhỏ (≤ vài trăm) |
| Token bucket (Lua, Hash) | Gần đúng, cho phép burst | Hằng số | Lưu lượng lớn |

**Cây quyết định nhanh:**

```text
Cần thứ tự theo một con số?
├─ Bảng xếp hạng                    → ZINCRBY / ZADD GT; top N bằng ZRANGE ... REV giới hạn
│    ├─ phá hoà theo thời điểm       → điểm ghép, kiểm tra < 2^53
│    ├─ bảng tuần/tháng              → ZUNIONSTORE định kỳ từ bảng ngày
│    └─ toàn cầu, cập nhật dồn dập    → chia nhỏ, gom cập nhật
├─ Sự kiện trong N giây gần nhất     → cửa sổ trượt bằng Lua; phần tử duy nhất
├─ Việc theo thời điểm chạy          → điểm = thời điểm; nhận việc bằng ZREM hoặc Lua
├─ Danh sách gần đây không trùng     → điểm = thời điểm, ZREMRANGEBYRANK giới hạn
└─ Điểm là id lớn                    → không: id vào phần tử, điểm là số đo
```

## 7. Góc phỏng vấn

Câu hỏi về sorted set gần như luôn là "thiết kế bảng xếp hạng". Người phỏng vấn muốn thấy bạn biết độ phức tạp, cách phá hoà và giới hạn của điểm.

:::interview "Thiết kế bảng xếp hạng cho 5 triệu người chơi bằng Redis. Hai người bằng điểm thì sao?"
**Cấu trúc câu trả lời:**

1. Sorted set: phần tử là id người chơi, điểm là điểm; `ZINCRBY` khi cộng điểm, `ZRANGE ... 0 9 REV WITHSCORES` cho top 10, `ZREVRANK` cho hạng: O(log N).
2. Bằng điểm thì Redis xếp theo thứ tự từ điển của phần tử; muốn "ai đạt trước đứng trên" thì ghép thời điểm vào điểm, kiểm tra tổng nhỏ hơn 2⁵³ vì điểm là double.
3. Bảng ngày riêng, bảng tuần/tháng dựng bằng `ZUNIONSTORE` định kỳ; đặt TTL.
4. Redis là bản dẫn xuất: điểm thật ở database, cập nhật Redis qua sự kiện, dựng lại khi mất.
5. Một key toàn cầu nhận mọi cập nhật là hot key: chia nhỏ hoặc gom cập nhật.

**Điểm cộng:** `ZADD GT` cho điểm cao nhất; "quanh tôi" bằng hạng; encoding listpack/skiplist và ngưỡng 128 phần tử.

**Câu trả lời bị trừ điểm:** "lưu điểm trong Hash rồi sắp xếp trong Java".
:::

:::interview "Giới hạn 100 request mỗi phút mỗi IP: cửa sổ cố định và cửa sổ trượt khác nhau thế nào? Làm cửa sổ trượt bằng Redis?"
**Trả lời:** cửa sổ cố định dùng `INCR` một key theo phút, rẻ nhưng cho qua tới 200 request quanh ranh giới (100 cuối phút này, 100 đầu phút sau). Cửa sổ trượt dùng sorted set, mỗi request một phần tử với điểm là thời điểm: `ZREMRANGEBYSCORE` bỏ phần cũ hơn 60 giây, `ZCARD` đếm, dưới giới hạn thì `ZADD` và đặt `PEXPIRE`; tất cả trong một Lua script để hai request đồng thời không cùng lọt. Phần tử phải duy nhất (id request), và bộ nhớ tỉ lệ với giới hạn, nên lưu lượng lớn chuyển sang token bucket.

**Câu trả lời bị trừ điểm:** "dùng `INCR` với `EXPIRE 60` là cửa sổ trượt".
:::

## Key takeaways

- Sorted set giữ phần tử không trùng theo (điểm, phần tử); bằng điểm thì xếp theo từ điển, không theo thời gian.
- `ZADD` có NX, XX, GT, LT, CH, INCR; GT cho điểm cao nhất, mặc định thì ghi đè.
- Top N, hạng, khoảng điểm là O(log N + M); luôn giới hạn M, không lấy cả tập lớn.
- Điểm là double: số nguyên trên 2⁵³ bị làm tròn; không dùng id lớn làm điểm, kiểm tra điểm ghép.
- Bảng tuần dựng bằng ZUNIONSTORE; cửa sổ trượt và hàng đợi hẹn giờ dùng điểm là thời điểm, gói trong Lua.
