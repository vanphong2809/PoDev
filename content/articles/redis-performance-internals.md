---
id: art-redis-performance-internals
slug: redis-performance-internals
title: "Vì sao Redis nhanh, và những lệnh làm nó đứng hình"
summary: "Event loop một luồng, I/O threads, round trip và pipelining, lệnh O(N) chặn mọi client, DEL so với UNLINK, cách tìm lệnh chậm bằng SLOWLOG và LATENCY, và các sự cố hiệu năng hay gặp trên production."
topic: redis
subtopic: "Hiệu năng"
level: intermediate
readTimeMin: 24
tags: [redis, performance, event-loop, pipelining, slowlog, latency, unlink, io-threads]
updatedAt: 2026-11-13
relatedQuestions: [q-redis-14, q-redis-15, q-redis-23]
relatedArticles: [redis-fundamentals, redis-data-structures, redis-atomicity-lua, redis-hot-key-big-key, redis-production-operations, redis-persistence]
---

Redis xử lý hàng trăm nghìn lệnh mỗi giây trên một luồng. Cũng chính luồng đó khiến một lệnh viết sai có thể làm mọi client chờ vài giây. Hiểu mô hình hiệu năng của Redis giúp bạn trả lời hai câu hỏi hay gặp nhất trên production: "vì sao API chậm dù Redis chỉ dùng 20% CPU?" và "vì sao cứ vài phút Redis lại timeout hàng loạt?".

## 1. Tổng quan: hiệu năng Redis là gì và tại sao cần hiểu

Mục này đặt ra hai vấn đề hiệu năng thật của ShopNow và giới thiệu mô hình giải thích cả hai.

### 1.1 Vấn đề cần giải quyết

Trang danh sách sản phẩm của ShopNow hiển thị 48 sản phẩm. Code lặp qua 48 id, mỗi id gọi `GET` một lần. Redis trả mỗi lệnh trong vài micro giây, nhưng mỗi lần gọi tốn 0,5 ms round trip mạng (số liệu minh hoạ). Kết quả: 48 × 0,5 ms = 24 ms chỉ để chờ mạng, nhiều hơn cả truy vấn database mà cache định thay thế. Dashboard Redis thấy CPU 15%, đội không hiểu vì sao trang vẫn chậm.

Vấn đề thứ hai ngược lại: cứ khoảng 10 phút, mọi service dùng Redis cùng báo timeout trong 1–2 giây. Nguyên nhân là một API quản trị gọi `HGETALL` trên hash 2 triệu field. Lệnh đó chạy 1,5 giây, và trong 1,5 giây ấy Redis không phục vụ ai khác.

### 1.2 Mô hình hiệu năng của Redis là gì

**Mô hình hiệu năng** của Redis có hai ý: (1) mỗi lệnh đơn giản rất rẻ, nên chi phí chủ yếu nằm ở **số lần đi về qua mạng**; (2) lệnh được thực thi **tuần tự trên một luồng**, nên thời gian của lệnh chậm nhất cộng vào thời gian chờ của mọi lệnh khác.

Hình dung một **quầy thu ngân siêu nhanh duy nhất**: quét mỗi món mất một giây, nhưng nếu bạn chạy về kệ lấy từng món rồi quay lại quầy, phần lớn thời gian là đi bộ (round trip). Mang cả giỏ tới một lần (pipelining) là nhanh nhất. Ngược lại, một khách đổ ra 2.000 món lẻ thì cả hàng phía sau đứng chờ (lệnh O(N)).

### 1.3 Dùng để làm gì

- Giảm độ trễ API bằng cách gộp lệnh: `MGET`, pipelining.
- Tìm nguyên nhân timeout định kỳ: `SLOWLOG`, `LATENCY`.
- Xoá dữ liệu lớn mà không chặn server: `UNLINK`, `FLUSHALL ASYNC`.
- Quyết định có bật I/O threads hay cần thêm shard (bài Cluster 3.2).

### 1.4 Vì sao cần hiểu (và khi nào không quan trọng)

| Kỹ thuật giảm round trip | Nguyên tử | Hợp khi |
|---|---|---|
| Lệnh nhiều key (`MGET`, `MSET`, `HMGET`) | Có, một lệnh | Cùng loại thao tác trên nhiều key |
| Pipelining | Không, các lệnh xen được với client khác | Nhiều lệnh khác nhau, không phụ thuộc kết quả nhau |
| `MULTI`/`EXEC` | Có, chạy liền một khối | Cần chạy liền, không cần đọc kết quả giữa chừng |
| Script Lua | Có, kèm logic điều kiện | Cần đọc rồi quyết định ghi trong một bước (bài 2.3) |

Khi nào không cần bận tâm: ứng dụng nhỏ, mỗi request gọi Redis một hai lần, dữ liệu nhỏ. Tối ưu round trip lúc đó không đổi được gì đáng kể.

### 1.5 Bài viết này đi qua những gì

- Vì sao một luồng vẫn nhanh và I/O threads làm gì.
- Round trip, pipelining và lệnh nhiều key.
- Lệnh nào chặn event loop và cách xoá dữ liệu lớn không chặn.
- Đo độ trễ, tìm lệnh chậm bằng `SLOWLOG` và `LATENCY`.
- Năm sự cố hiệu năng điển hình.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| RTT (round trip time) | Thời gian gói tin đi tới server và quay về | 0,2–1 ms trong cùng data center |
| Pipelining | Gửi nhiều lệnh liên tiếp không chờ kết quả từng lệnh, rồi đọc kết quả một lượt | 48 `GET` trong một round trip |
| Event loop | Vòng lặp một luồng đọc lệnh, thực thi, ghi kết quả | Luồng chính của `redis-server` |
| I/O threads | Luồng phụ (Redis 6+) đọc ghi socket song song, không thực thi lệnh | `io-threads 4` |
| Lệnh chặn (blocking) | Lệnh tốn nhiều thời gian thực thi làm mọi client khác chờ | `KEYS`, `HGETALL` hash lớn |
| Lazy free | Giải phóng bộ nhớ ở luồng nền thay vì luồng chính | `UNLINK`, `FLUSHALL ASYNC` |
| SLOWLOG | Danh sách lệnh có thời gian thực thi vượt ngưỡng | `SLOWLOG GET 10` |
| Latency monitor | Ghi lại sự kiện gây trễ (lệnh, fork, expire...) | `LATENCY LATEST` |

Mô hình tư duy: **độ trễ client nhìn thấy = RTT + thời gian chờ trong hàng + thời gian thực thi**. Pipelining giảm phần RTT; tránh lệnh chậm giảm phần chờ trong hàng của mọi người; thời gian thực thi của lệnh O(1) gần như không đáng kể.

## 3. Cơ chế hoạt động

Mục này giải thích từng thành phần trong công thức độ trễ ở trên.

### 3.1 Vì sao một luồng vẫn nhanh

Redis thực thi lệnh trên **một luồng chính** vì bốn lý do bổ trợ nhau:

1. **Dữ liệu trong RAM:** truy cập bộ nhớ tính bằng nano giây, không có I/O đĩa trên đường đọc ghi (persistence chạy ở luồng hoặc process khác, bài 2.4).
2. **Không có khoá:** một luồng nghĩa là không cần mutex quanh cấu trúc dữ liệu, không có tranh chấp, không có deadlock. Code đơn giản, cache CPU được dùng hiệu quả.
3. **I/O multiplexing:** một luồng theo dõi hàng nghìn socket bằng epoll, chỉ xử lý socket nào có dữ liệu sẵn, không có luồng nào ngồi chờ.
4. **Cấu trúc dữ liệu tối ưu:** bảng băm tăng dần kích thước từng bước (incremental rehash), skiplist, listpack cho cấu trúc nhỏ.

Với lệnh đơn giản, một instance Redis thường đạt hàng trăm nghìn lệnh mỗi giây, nhiều hơn khi có pipelining (số liệu cụ thể phụ thuộc phần cứng; đo bằng `redis-benchmark`, mục 4.1). Giới hạn thật thường là **CPU của một nhân** và **băng thông mạng**, không phải RAM.

Redis không hoàn toàn một luồng: các **luồng nền** (bio) đóng file, `fsync` AOF, giải phóng bộ nhớ lazy free; persistence dùng **process con** (fork). Nhưng mọi lệnh của client vẫn được thực thi tuần tự trên luồng chính.

**Hệ quả thực tế:** một instance Redis chỉ dùng được khoảng một nhân CPU cho thực thi lệnh. Khi CPU luồng chính gần 100%, thêm nhân không giúp; cần giảm lệnh tốn kém, dùng replica cho đọc, hoặc chia dữ liệu ra nhiều shard.

### 3.2 I/O threads từ Redis 6

Khi có hàng nghìn client và value lớn, phần đọc byte từ socket, phân tích RESP và ghi kết quả ra socket có thể chiếm phần lớn thời gian của luồng chính. Redis 6.0 thêm **I/O threads**:

1. Luồng chính gom các client có dữ liệu sẵn sàng.
2. Chia cho các I/O thread đọc socket và phân tích lệnh song song (khi bật `io-threads-do-reads yes`).
3. Luồng chính **thực thi tuần tự** các lệnh đã phân tích.
4. Chia việc ghi kết quả ra socket cho các I/O thread.

Mặc định `io-threads 1` (tắt). Tài liệu cấu hình khuyên chỉ bật khi máy có ít nhất 4 nhân và chừa ít nhất một nhân trống, ví dụ 4 nhân thì `io-threads 2` hoặc 3. Redis 8 viết lại cơ chế này để tận dụng đa luồng tốt hơn; Valkey 8 cũng có cách làm riêng. Dù phiên bản nào, **thực thi lệnh vẫn là một luồng**, nên I/O threads không giúp gì với lệnh O(N).

**Hệ quả thực tế:** bật I/O threads khi profiling cho thấy luồng chính tốn nhiều thời gian cho đọc ghi mạng (nhiều client, value vài KB trở lên); không bật để chữa lệnh chậm.

### 3.3 Round trip và pipelining

Không có pipelining, mỗi lệnh phải chờ kết quả rồi mới gửi lệnh sau. Với pipelining, client gửi liên tiếp nhiều lệnh, Redis xử lý lần lượt và **xếp kết quả vào output buffer**, client đọc cả loạt kết quả sau. Sơ đồ dưới so sánh hai cách lấy 3 sản phẩm:

```flow
title: Không pipelining: 3 round trip; có pipelining: 1 round trip
actors: Service danh sách, Mạng, Redis
Service danh sách -> Redis: GET product:1 | Round trip 1: chờ kết quả rồi mới gửi tiếp.
Redis --> Service danh sách: value 1
Service danh sách -> Redis: GET product:2 | Round trip 2.
Redis --> Service danh sách: value 2
Service danh sách -> Redis: GET product:3 | Round trip 3; với 48 sản phẩm là 48 lần.
Redis --> Service danh sách: value 3
note: Pipelining: gửi cả ba lệnh liền nhau rồi đọc kết quả
Service danh sách -> Redis: GET product:1 / GET product:2 / GET product:3 | Một lần ghi socket.
Redis -> Redis: thực thi lần lượt, xếp kết quả vào output buffer | Lệnh của client khác có thể xen giữa.
Redis --> Service danh sách: value 1 / value 2 / value 3 | Một round trip cho cả lô.
```

Ba điều cần nhớ về pipelining:

- **Không nguyên tử:** lệnh của client khác có thể chạy xen giữa các lệnh trong pipeline. Cần chạy liền thì dùng `MULTI`/`EXEC` hoặc Lua.
- **Không dùng được khi lệnh sau cần kết quả lệnh trước** (đọc giá rồi quyết định ghi): mỗi bước phụ thuộc là một round trip, hoặc chuyển logic vào Lua.
- **Tốn bộ nhớ hai phía:** Redis giữ toàn bộ kết quả trong output buffer tới khi client đọc. Pipeline 1 triệu lệnh có thể làm output buffer phình hàng trăm MB. Chia lô 100–1.000 lệnh.

`MGET`, `MSET`, `HMGET` là cách gộp đơn giản hơn khi cùng một loại thao tác, và là lệnh nguyên tử. Trong Redis Cluster, lệnh nhiều key chỉ chạy được khi mọi key cùng slot; Lettuce tự tách `MGET` theo slot khi dùng client cluster (bài 3.2).

**Hệ quả thực tế:** vòng lặp gọi Redis tuần tự là nguyên nhân số một của "Redis nhanh mà API chậm". Gộp bằng `MGET` hoặc pipeline biến 48 round trip thành 1.

### 3.4 Lệnh chặn event loop

Một lệnh chạy 800 ms nghĩa là mọi lệnh khác của mọi client phải chờ ít nhất phần còn lại của 800 ms đó. Sơ đồ dưới cho thấy một lệnh O(N) ảnh hưởng tới client không liên quan:

```flow
title: Một lệnh O(N) làm mọi client khác chờ
actors: API quản trị, Redis (luồng chính), Service giỏ hàng, Service đăng nhập
API quản trị -> Redis (luồng chính): HGETALL campaign:42:participants | Hash 2 triệu field.
Redis (luồng chính) -> Redis (luồng chính): duyệt 2 triệu field, dựng kết quả 150 MB | Khoảng 1,5 giây (số liệu minh hoạ).
Service giỏ hàng -> Redis (luồng chính): HINCRBY cart:user:42 sku-7 1 | Đã nằm trong buffer đọc, chưa được thực thi.
Service đăng nhập -> Redis (luồng chính): GET auth:session:abc | Cũng phải chờ.
Service giỏ hàng -x Redis (luồng chính): timeout sau 500 ms | Lỗi dù lệnh của nó chỉ tốn vài micro giây.
Service đăng nhập -x Redis (luồng chính): timeout sau 500 ms | Người dùng bị đẩy ra trang đăng nhập.
Redis (luồng chính) --> API quản trị: 150 MB kết quả | Gửi xong còn chiếm băng thông mạng.
note: SLOWLOG chỉ ghi HGETALL; hai lệnh bị timeout không hề chậm khi tới lượt chạy
```

Những nguồn chặn hay gặp:

| Nguồn | Vì sao chậm | Thay bằng |
|---|---|---|
| `KEYS pattern` | O(N) toàn keyspace | `SCAN` theo lô |
| `HGETALL`, `SMEMBERS`, `LRANGE 0 -1`, `ZRANGE 0 -1` trên cấu trúc lớn | O(N) và kết quả lớn | `HSCAN`/`SSCAN`/`ZSCAN`, phân trang, thiết kế lại |
| `DEL` key lớn (hash hàng triệu field) | Giải phóng từng phần tử trên luồng chính | `UNLINK` |
| `FLUSHALL`, `FLUSHDB` | Giải phóng toàn bộ dữ liệu | `FLUSHALL ASYNC` |
| `SUNION`, `ZUNIONSTORE`, `SORT` trên tập lớn | Chi phí theo kích thước đầu vào | Tính trước, chạy ngoài giờ cao điểm, trên replica |
| Script Lua vòng lặp lớn | Script chạy trọn trên luồng chính | Giới hạn kích thước, chia nhỏ (bài 2.3) |
| Key hết hạn hàng loạt cùng lúc | Chu kỳ xoá chủ động lặp nhiều lần | TTL có thêm độ lệch ngẫu nhiên |

`UNLINK` hoạt động như sau: luồng chính chỉ gỡ key khỏi keyspace (O(1)), rồi nếu value lớn, đẩy việc giải phóng sang luồng nền; value nhỏ thì giải phóng luôn vì đẩy sang luồng nền còn tốn hơn. Các tham số `lazyfree-lazy-eviction`, `lazyfree-lazy-expire`, `lazyfree-lazy-server-del`, `lazyfree-lazy-user-del` (Redis 6.0+, mặc định `no` ở Redis 7.x) cho phép eviction, hết hạn và `DEL` cũng giải phóng ở luồng nền.

**Hệ quả thực tế:** `SLOWLOG` chỉ đo **thời gian thực thi**, không tính thời gian chờ trong hàng hay mạng. Client timeout mà `SLOWLOG` của chính lệnh đó trống là dấu hiệu của **một lệnh khác** đang chặn; tìm nó trong `SLOWLOG` ở cùng thời điểm.

### 3.5 Các nguồn trễ ngoài lệnh

Không phải mọi đợt trễ đều do lệnh. Bốn nguồn khác cần loại trừ khi điều tra:

1. **Fork để lưu RDB hoặc rewrite AOF:** process cha bị dừng trong lúc sao chép page table, có thể hàng chục tới hàng trăm ms với dataset lớn (bài 2.4).
2. **`fsync` AOF chậm** khi đĩa bận, với `appendfsync always` hoặc khi luồng nền chưa kịp.
3. **Swap:** hệ điều hành đẩy một phần bộ nhớ Redis ra đĩa, truy cập bộ nhớ bỗng tốn mili giây. Kiểm tra bằng `INFO memory` và `/proc/<pid>/smaps`.
4. **Độ trễ nội tại của máy ảo** (hypervisor, noisy neighbor): đo bằng `redis-cli --intrinsic-latency` chạy trên chính máy chủ Redis.

**Hệ quả thực tế:** điều tra trễ theo thứ tự: mạng và client → `SLOWLOG` → `LATENCY LATEST` (có ghi sự kiện `fork`, `aof-fsync-always`, `expire-cycle`...) → hệ điều hành.

## 4. Sử dụng trong thực tế

Mục này áp dụng các cơ chế trên vào ShopNow: đo, gộp lệnh, tìm lệnh chậm, xoá dữ liệu lớn.

### 4.1 Đo trước khi tối ưu

Ba lệnh cho ba câu hỏi khác nhau:

```bash
# 1. Độ trễ từ máy ứng dụng tới Redis (gồm mạng): PING liên tục
redis-cli -h redis.shopnow.internal --latency
min: 0, max: 3, avg: 0.31 (12034 samples)

# 2. Độ trễ nội tại của máy chủ Redis: chạy TRÊN máy chủ, 30 giây
redis-cli --intrinsic-latency 30
Max latency so far: 182 microseconds.

# 3. Thông lượng: 50 client, có và không có pipelining 16 lệnh
redis-benchmark -h redis.shopnow.internal -t get,set -n 200000 -q
redis-benchmark -h redis.shopnow.internal -t get,set -n 200000 -q -P 16
```

Cách đọc: `--latency` trung bình 0,31 ms là RTT điển hình trong cùng vùng; nếu `max` thường xuyên vài chục ms thì cần tìm nguyên nhân trước khi tối ưu code. `--intrinsic-latency` vài trăm micro giây là bình thường với máy ảo; vài chục ms là máy chủ có vấn đề. `redis-benchmark` với `-P 16` thường cho thông lượng gấp nhiều lần không pipeline, minh hoạ rõ chi phí round trip. Không chạy `redis-benchmark` trên Redis production đang phục vụ: nó tạo tải thật và ghi key thật.

### 4.2 Gộp lệnh khi đọc danh sách sản phẩm

Phiên bản sai gọi `GET` trong vòng lặp. Phiên bản đúng dùng `MGET` qua `multiGet`:

```java
// Sai: 48 round trip
List<ProductView> slow = ids.stream()
    .map(id -> productTemplate.opsForValue().get("catalog:product:" + id))
    .toList();

// Đúng: 1 round trip (MGET); thứ tự kết quả khớp thứ tự key, key thiếu trả null
List<String> keys = ids.stream().map(id -> "catalog:product:" + id).toList();
List<ProductView> cached = productTemplate.opsForValue().multiGet(keys);

List<Long> missingIds = new ArrayList<>();
for (int i = 0; i < ids.size(); i++) {
    if (cached.get(i) == null) missingIds.add(ids.get(i));
}
Map<Long, ProductView> fromDb = productRepository.findViews(missingIds); // một truy vấn IN (...)
```

Sau khi lấy phần thiếu từ database, ghi chúng vào Redis bằng pipeline kèm TTL (vì `MSET` không đặt được TTL):

```java
productTemplate.executePipelined(new SessionCallback<Object>() {
    @Override
    public <K, V> Object execute(RedisOperations<K, V> ops) {
        @SuppressWarnings("unchecked")
        var typed = (RedisOperations<String, ProductView>) ops;
        fromDb.forEach((id, view) ->
            typed.opsForValue().set("catalog:product:" + id, view, Duration.ofMinutes(10)));
        return null;   // kết quả từng lệnh trả về qua giá trị của executePipelined
    }
});
```

Kết quả đo ở ShopNow (số liệu minh hoạ): thời gian lấy cache cho trang danh sách giảm từ khoảng 24 ms xuống dưới 1 ms. Kiểm chứng bằng metric `lettuce.command.completion` theo tag `command=MGET` và đếm số lệnh mỗi request bằng `INFO commandstats` trước và sau.

### 4.3 Tìm lệnh chậm bằng `SLOWLOG`

Hai tham số điều khiển `SLOWLOG`: `slowlog-log-slower-than` (micro giây, mặc định 10000 = 10 ms) và `slowlog-max-len` (mặc định 128 mục). ShopNow hạ ngưỡng xuống 5 ms và giữ 1.000 mục:

```bash
redis-cli CONFIG SET slowlog-log-slower-than 5000
redis-cli CONFIG SET slowlog-max-len 1000
redis-cli SLOWLOG GET 3
1) 1) (integer) 8812                 # id
   2) (integer) 1763017201           # thời điểm (Unix)
   3) (integer) 1493211              # thời gian thực thi: 1,49 giây
   4) 1) "HGETALL"
      2) "campaign:42:participants"
   5) "10.0.3.17:52144"              # địa chỉ client
   6) "admin-api"                    # tên client nếu đã đặt (CLIENT SETNAME)
```

Mục này chỉ ra đúng lệnh, key, client gây chặn. Để cột 6 hữu ích, đặt tên client cho mỗi ứng dụng (`spring.data.redis.client-name=admin-api`). Nhớ `CONFIG SET` chỉ có hiệu lực tới khi restart; ghi giá trị vào file cấu hình hoặc parameter group của dịch vụ managed. Thu thập `SLOWLOG` định kỳ (mỗi phút) vào hệ thống log để có lịch sử, vì danh sách là vòng tròn và mục cũ bị đẩy ra.

### 4.4 Latency monitor

`SLOWLOG` chỉ thấy lệnh. Latency monitor ghi cả các sự kiện khác (fork, fsync, chu kỳ expire). Bật với ngưỡng 50 ms:

```bash
redis-cli CONFIG SET latency-monitor-threshold 50
redis-cli LATENCY LATEST
1) 1) "fork"              # loại sự kiện
   2) (integer) 1763017560
   3) (integer) 310       # lần gần nhất: 310 ms
   4) (integer) 420       # lớn nhất từng ghi nhận
redis-cli LATENCY DOCTOR  # phân tích bằng lời và gợi ý cấu hình
```

Ở ví dụ trên, sự kiện `fork` 310 ms cho thấy đợt trễ định kỳ không đến từ lệnh nào mà từ việc lưu RDB (bài 2.4 xử lý). Mặc định `latency-monitor-threshold 0` (tắt); bật với ngưỡng vài chục ms có chi phí rất nhỏ.

### 4.5 Xoá dữ liệu lớn không chặn server

Chiến dịch khuyến mãi kết thúc, cần xoá hash `campaign:42:participants` 2 triệu field. Ba cách:

```bash
# Sai: giải phóng 2 triệu field trên luồng chính, có thể chặn hàng trăm ms tới vài giây
DEL campaign:42:participants

# Đúng: gỡ khỏi keyspace ngay, giải phóng ở luồng nền
UNLINK campaign:42:participants

# Bật mặc định cho cả DEL, eviction, expire (Redis 6.0+)
CONFIG SET lazyfree-lazy-user-del yes
CONFIG SET lazyfree-lazy-eviction yes
CONFIG SET lazyfree-lazy-expire yes
```

Trên phiên bản quá cũ không có `UNLINK` (trước 4.0), cách duy nhất là xoá dần: `HSCAN` từng lô 500 field rồi `HDEL` lô đó, lặp tới hết, sau đó `DEL` key rỗng. Cách này vẫn hữu ích khi muốn kiểm soát tải tuyệt đối. Kiểm chứng: chạy `redis-cli --latency` ở cửa sổ khác trong lúc xoá; với `UNLINK`, độ trễ không đổi.

### 4.6 Khi nào bật I/O threads

ShopNow có cụm Redis phục vụ session với 3.000 kết nối, mỗi value khoảng 4 KB. Profiling (`INFO cpu`: `used_cpu_sys_main_thread`, `used_cpu_user_main_thread`) cho thấy luồng chính ở 85% CPU, phần lớn ở `sys` (đọc ghi socket). Máy có 8 nhân:

```text
# redis.conf
io-threads 4
io-threads-do-reads yes
```

Sau khi bật, CPU luồng chính giảm và thông lượng tăng (đo lại bằng benchmark trên môi trường staging với cùng số kết nối). Nếu CPU chủ yếu ở `user` vì lệnh nặng, I/O threads không giúp: cần giảm lệnh nặng hoặc chia shard. Trên dịch vụ managed (ElastiCache), nhà cung cấp tự quản lý cơ chế tương đương, bạn chọn loại node nhiều nhân hơn.

### 4.7 Ngăn lệnh nguy hiểm từ đầu

Cách bền vững nhất là không cho ứng dụng gọi lệnh chặn. Với ACL (Redis 6+), tạo user ứng dụng không có quyền với nhóm lệnh nguy hiểm:

```bash
ACL SETUSER catalog-app on >${PASSWORD} ~catalog:* &* +@all -@dangerous -keys -flushall -flushdb
ACL DRYRUN catalog-app KEYS *
"This user has no permissions to run the 'keys' command"
```

`-@dangerous` bỏ các lệnh quản trị và lệnh có thể gây hại (`KEYS`, `FLUSHALL`, `CONFIG`, `DEBUG`, `MONITOR`...). `ACL DRYRUN` (Redis 7.0+) kiểm tra quyền mà không chạy lệnh thật, dùng trong CI để chắc cấu hình đúng.

### 4.8 Biết lệnh nào tốn thời gian nhất bằng `INFO commandstats`

`SLOWLOG` chỉ thấy từng lệnh vượt ngưỡng. Để biết **tổng** thời gian CPU đi vào đâu, dùng `INFO commandstats`: mỗi lệnh có số lần gọi, tổng micro giây, trung bình mỗi lần, và từ Redis 6.2 có thêm số lần bị từ chối và số lần lỗi.

```bash
redis-cli INFO commandstats | sort -t= -k3 -n -r | head -5
cmdstat_hgetall:calls=12811,usec=98123311,usec_per_call=7659.36,rejected_calls=0,failed_calls=0
cmdstat_get:calls=91822013,usec=71203002,usec_per_call=0.78,rejected_calls=0,failed_calls=0
cmdstat_zrange:calls=4401223,usec=18212330,usec_per_call=4.14,rejected_calls=0,failed_calls=0
redis-cli CONFIG RESETSTAT     # đặt lại bộ đếm để đo một khoảng thời gian mới
```

Cách đọc ví dụ trên (số liệu minh hoạ): `GET` được gọi 91 triệu lần nhưng mỗi lần chỉ 0,78 micro giây; `HGETALL` chỉ 12.811 lần nhưng trung bình 7,6 ms và **tổng thời gian lớn hơn cả `GET`**. Đó là ứng viên đầu tiên cần sửa. Quy trình ShopNow dùng khi Redis có CPU cao: `CONFIG RESETSTAT`, chờ 10 phút giờ cao điểm, lấy `commandstats`, sắp theo `usec`, xem 3 lệnh đầu, rồi dùng `SLOWLOG` để biết key và client cụ thể.

Từ Redis 6.2, `INFO errorstats` đếm lỗi theo loại (`errorstat_WRONGTYPE`, `errorstat_OOM`, `errorstat_NOPERM`). Đưa cả hai mục vào exporter Prometheus (`redis_exporter` thu thập sẵn) để có biểu đồ theo thời gian thay vì chỉ một ảnh chụp lúc điều tra. Một bước nhảy đột ngột của `usec_per_call` cho một lệnh O(1) như `GET` thường không phải do lệnh đó, mà do value đột nhiên lớn lên (ai đó bắt đầu cache object cỡ MB), đáng kiểm tra bằng `MEMORY USAGE` trên vài key mẫu.

## 5. Bẫy thường gặp và sự cố

### 5.1 Vòng lặp `GET` làm API chậm dù Redis rảnh

- **Triệu chứng:** API danh sách 30–60 ms, Redis CPU 15%, `SLOWLOG` trống.
- **Nguyên nhân:** mỗi request gửi hàng chục lệnh tuần tự, chi phí là RTT.
- **Phát hiện:** `INFO commandstats` thấy `calls` của `GET` gấp hàng chục lần số request; tracing (OpenTelemetry) thấy chuỗi span Redis nối đuôi.
- **Khắc phục:** `MGET`, pipeline.
- **Phòng ngừa:** review code tìm lời gọi Redis trong vòng lặp; cảnh báo khi số lệnh Redis mỗi request vượt ngưỡng.

### 5.2 `HGETALL` trên hash 2 triệu field

- **Triệu chứng:** timeout định kỳ ở nhiều service không liên quan; `SLOWLOG` thấy `HGETALL` hơn 1 giây.
- **Nguyên nhân:** cấu trúc không giới hạn kích thước được đọc toàn bộ.
- **Phát hiện:** `SLOWLOG GET`, `redis-cli --bigkeys`.
- **Khắc phục:** thay bằng `HLEN`, `HSCAN`, hoặc lưu bản tổng hợp riêng.
- **Phòng ngừa:** thiết kế giới hạn kích thước (chia key theo bucket, bài 4.1); cảnh báo khi key vượt ngưỡng phần tử.

### 5.3 `DEL` key lớn lúc nửa đêm

- **Triệu chứng:** job dọn dẹp chạy 0 giờ, Redis không trả lời 3 giây, Sentinel bắt đầu thủ tục đánh dấu master không phản hồi.
- **Nguyên nhân:** `DEL` một sorted set hàng chục triệu phần tử, giải phóng trên luồng chính.
- **Phát hiện:** `SLOWLOG` thấy `DEL` với thời gian lớn; `LATENCY LATEST` có sự kiện `command`.
- **Khắc phục:** chuyển sang `UNLINK`.
- **Phòng ngừa:** bật `lazyfree-lazy-user-del yes`, `lazyfree-lazy-expire yes`; key lớn có TTL thì khi hết hạn cũng giải phóng ở luồng nền.

### 5.4 Pipeline 2 triệu lệnh làm bộ nhớ tăng vọt

- **Triệu chứng:** job nạp dữ liệu đầu ngày làm `used_memory` tăng thêm vài GB trong vài giây, client của job bị Redis ngắt kết nối.
- **Nguyên nhân:** gửi toàn bộ lệnh trong một pipeline, Redis giữ kết quả trong output buffer của client; vượt giới hạn hoặc đẩy bộ nhớ sát `maxmemory`.
- **Phát hiện:** `CLIENT LIST` thấy `omem` (output buffer) của client job rất lớn; log Redis ghi đóng client vì vượt giới hạn.
- **Khắc phục:** chia lô 1.000 lệnh, đọc kết quả sau mỗi lô.
- **Phòng ngừa:** thư viện nạp dữ liệu dùng chung có giới hạn kích thước lô; theo dõi `mem_clients_normal` trong `INFO memory`.

### 5.5 `MONITOR` trên production

- **Triệu chứng:** thông lượng Redis giảm mạnh và độ trễ tăng ngay khi một kỹ sư "xem thử Redis đang nhận lệnh gì".
- **Nguyên nhân:** `MONITOR` gửi mọi lệnh của mọi client tới client theo dõi; với hàng chục nghìn lệnh mỗi giây, chi phí định dạng và gửi đi rất lớn, output buffer của client `MONITOR` phình.
- **Phát hiện:** `CLIENT LIST` thấy client có `cmd=monitor`.
- **Khắc phục:** `CLIENT KILL` client đó.
- **Phòng ngừa:** chặn `MONITOR` bằng ACL (nằm trong `@dangerous`); dùng `SLOWLOG`, `INFO commandstats`, tracing phía ứng dụng để biết lệnh nào đang chạy.

## 6. Trade-off, so sánh và khi nào không dùng

| Tình huống | Lựa chọn | Lý do |
|---|---|---|
| Đọc nhiều key cùng loại | `MGET` / `HMGET` | Một lệnh, nguyên tử, đơn giản nhất |
| Nhiều lệnh khác loại, độc lập | Pipeline theo lô | Một round trip, không cần nguyên tử |
| Đọc rồi quyết định ghi | Lua | Một bước, nguyên tử (bài 2.3) |
| CPU luồng chính cao do mạng | I/O threads | Song song hoá đọc ghi socket |
| CPU luồng chính cao do lệnh | Giảm lệnh nặng, replica, chia shard | I/O threads không giúp |
| Xoá cấu trúc lớn | `UNLINK`, lazyfree | Không chặn luồng chính |

Không nên tối ưu round trip bằng cách gom mọi dữ liệu vào một key lớn để "chỉ một lệnh": đổi vấn đề RTT lấy vấn đề big key (bài 4.1).

## 7. Góc phỏng vấn

:::interview "Vì sao Redis xử lý lệnh một luồng mà vẫn nhanh? I/O threads từ Redis 6 làm gì?"
Dữ liệu trong RAM, không có khoá nên không tranh chấp, epoll cho phép một luồng phục vụ hàng nghìn kết nối, cấu trúc dữ liệu được tối ưu; lệnh đơn giản chỉ tốn micro giây nên giới hạn thường là mạng và một nhân CPU. I/O threads song song hoá việc đọc, phân tích và ghi socket, còn thực thi lệnh vẫn tuần tự, nên chúng giúp khi nhiều kết nối và value lớn, không giúp với lệnh O(N). Bị trừ điểm: nói Redis 6 đã đa luồng hoàn toàn.
:::

:::interview "Lệnh nào có thể chặn Redis? Dùng `SLOWLOG` và `LATENCY` để tìm thế nào?"
Lệnh O(N) trên dữ liệu lớn: `KEYS`, `HGETALL`/`SMEMBERS`/`LRANGE 0 -1` trên cấu trúc lớn, `DEL` key lớn, `FLUSHALL` đồng bộ, phép hợp trên tập lớn, script Lua dài; ngoài lệnh còn có fork, fsync, swap. `SLOWLOG GET` cho lệnh, key, client có thời gian thực thi vượt ngưỡng (không tính chờ và mạng); `LATENCY LATEST`/`DOCTOR` cho sự kiện như fork. Client timeout mà lệnh của nó không có trong `SLOWLOG` nghĩa là bị một lệnh khác chặn.
:::

## Key takeaways

- Độ trễ client = RTT + thời gian chờ sau lệnh khác + thời gian thực thi; lệnh O(1) gần như không tốn thời gian thực thi.
- Gộp lệnh bằng `MGET` hoặc pipeline theo lô 100–1.000; pipeline không nguyên tử.
- Một lệnh O(N) chặn mọi client; dùng `SCAN`, `UNLINK`, `FLUSHALL ASYNC`, bật lazyfree.
- I/O threads chỉ song song hoá đọc ghi mạng; thực thi lệnh vẫn là một luồng.
- Điều tra trễ bằng `--latency`, `SLOWLOG`, `LATENCY LATEST`; chặn lệnh nguy hiểm bằng ACL.
