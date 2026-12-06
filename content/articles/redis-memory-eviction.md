---
id: art-redis-memory-eviction
slug: redis-memory-eviction
title: "Bộ nhớ Redis: maxmemory, eviction policy, encoding và phân mảnh"
summary: "Redis dùng bộ nhớ vào đâu, maxmemory và các eviction policy, LRU và LFU xấp xỉ, lỗi OOM, encoding listpack, phân mảnh, output buffer của client, ước lượng dung lượng và điều tra bộ nhớ tăng."
topic: redis
subtopic: "Bộ nhớ"
level: advanced
readTimeMin: 28
tags: [redis, memory, maxmemory, eviction, lru, lfu, fragmentation, listpack]
updatedAt: 2026-11-13
relatedQuestions: [q-redis-28, q-redis-29]
relatedArticles: [redis-persistence, redis-data-structures, redis-hot-key-big-key, redis-production-operations, redis-real-world-problems, redis-pubsub-streams, redis-key-design]
---

Bộ nhớ là tài nguyên quý nhất của Redis, và cũng là nguồn của những sự cố khó hiểu nhất: người dùng bị đăng xuất hàng loạt dù không ai xoá session, lệnh ghi bị từ chối dù dashboard báo còn RAM, hệ điều hành báo Redis dùng 18 GB trong khi Redis tự báo 9 GB. Bài này giải thích Redis dùng bộ nhớ vào đâu, eviction chọn key nào để xoá, vì sao bộ nhớ thật lớn hơn bộ nhớ dữ liệu, và cách điều tra từng triệu chứng.

## 1. Tổng quan: quản lý bộ nhớ Redis là gì và tại sao cần

Mục này kể hai sự cố bộ nhớ của ShopNow và giới thiệu các công cụ để tránh chúng.

### 1.1 Vấn đề cần giải quyết

Giai đoạn đầu, ShopNow để cache sản phẩm và session đăng nhập chung một Redis 8 GB với `maxmemory-policy allkeys-lru`. Một buổi tối, đội marketing chạy chiến dịch, số sản phẩm được xem tăng gấp ba, cache phình lên chạm `maxmemory`. Redis bắt đầu xoá key ít dùng gần đây nhất, và session của những người dùng đang mở trang thanh toán nhưng chưa thao tác vài phút thuộc nhóm đó. Hàng nghìn người bị đẩy về trang đăng nhập giữa lúc thanh toán.

Đội tách session sang instance riêng với `volatile-lru` "cho an toàn". Vài tuần sau, instance session báo `OOM command not allowed when used memory > 'maxmemory'` cho mọi lệnh đăng nhập mới: một tính năng mới ghi dữ liệu "nhớ thiết bị" không có TTL, `volatile-lru` không có key nào để xoá.

### 1.2 Quản lý bộ nhớ Redis là gì

Redis có ba lớp cơ chế quản lý bộ nhớ:

- **Giới hạn và eviction:** `maxmemory` đặt trần; khi chạm trần, **eviction policy** quyết định xoá key nào hoặc từ chối ghi.
- **Biểu diễn dữ liệu (encoding):** cấu trúc nhỏ được lưu dạng nén, lớn thì chuyển sang dạng đầy đủ, chênh nhau nhiều lần về bộ nhớ.
- **Cấp phát:** Redis dùng allocator jemalloc; bộ nhớ đã giải phóng không nhất thiết trả lại hệ điều hành ngay, tạo ra **phân mảnh**.

Phép so sánh: Redis như một **bãi đỗ xe có sức chứa cố định**. `maxmemory` là số chỗ; eviction policy là quy tắc khi bãi đầy: kéo xe đỗ lâu nhất không dùng (LRU), kéo xe ít được dùng nhất (LFU), chỉ kéo xe có vé tạm (volatile), hay đóng cổng không nhận xe mới (noeviction). Phân mảnh giống các khoảng trống lẻ giữa xe: tổng diện tích trống đủ, nhưng không xếp thêm được xe lớn.

### 1.3 Dùng để làm gì

- Giữ Redis không vượt RAM máy, không bị OOM killer giết.
- Chọn đúng hành vi khi đầy cho từng loại dữ liệu: cache được xoá, giỏ hàng thì không.
- Ước lượng dung lượng trước khi thêm tính năng hoặc mở rộng.
- Điều tra khi bộ nhớ tăng bất thường hay khi bộ nhớ hệ điều hành báo khác với Redis.

### 1.4 Vì sao cần chọn policy cẩn thận (và khi nào không quan trọng)

| Policy | Xoá gì khi đầy | Hợp với |
|---|---|---|
| `noeviction` (mặc định) | Không xoá; lệnh ghi làm tăng bộ nhớ bị lỗi | Dữ liệu không được mất (giỏ hàng, hàng đợi) |
| `allkeys-lru` | Key ít được dùng gần đây nhất, trong mọi key | Cache thuần |
| `allkeys-lfu` | Key ít được dùng nhất (tần suất), trong mọi key | Cache có tập key nóng ổn định |
| `volatile-lru`, `volatile-lfu` | Như trên, chỉ trong key có TTL | Trộn cache (có TTL) với dữ liệu cố định (không TTL) |
| `volatile-ttl` | Key có TTL sắp hết hạn nhất | Hiếm dùng |
| `allkeys-random`, `volatile-random` | Ngẫu nhiên | Truy cập đều, cần chi phí thấp nhất |

Khi nào policy không quan trọng: dữ liệu luôn nhỏ hơn nhiều so với `maxmemory` (vẫn nên đặt `maxmemory` để có giới hạn). Khi nào policy không cứu được: một tính năng ghi dữ liệu không có TTL với tốc độ lớn; eviction chỉ trì hoãn, cần sửa thiết kế.

### 1.5 Bài viết này đi qua những gì

- Redis dùng bộ nhớ vào đâu, `used_memory` khác `used_memory_rss` thế nào.
- Vòng eviction, LRU và LFU xấp xỉ, khi nào eviction thất bại thành lỗi OOM.
- Encoding và ngưỡng chuyển đổi; phân mảnh và activedefrag; output buffer của client.
- Thực hành: chọn policy, ước lượng dung lượng, đọc `INFO memory`, giảm bộ nhớ, giới hạn client.
- Vận hành production và sáu sự cố bộ nhớ.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| `maxmemory` | Trần bộ nhớ cho dữ liệu; 0 là không giới hạn (mặc định 64-bit) | `maxmemory 8gb` |
| Eviction | Xoá key để giải phóng bộ nhớ khi chạm trần | `evicted_keys` trong `INFO stats` |
| LRU / LFU | Ít được dùng gần đây nhất / ít được dùng thường xuyên nhất | `allkeys-lfu` |
| `maxmemory-samples` | Số key lấy mẫu mỗi lần chọn key để xoá | Mặc định 5 |
| `used_memory` | Bộ nhớ Redis đã cấp phát qua allocator | `INFO memory` |
| `used_memory_rss` | Bộ nhớ hệ điều hành thấy process đang chiếm | Thường lớn hơn `used_memory` |
| Phân mảnh | Bộ nhớ đã giữ nhưng không dùng được hiệu quả | `mem_fragmentation_ratio` |
| Encoding | Cách biểu diễn bên trong của một value | `listpack`, `hashtable`, `skiplist` |
| Output buffer | Bộ đệm kết quả chờ gửi tới client | `omem` trong `CLIENT LIST` |
| `OOM command not allowed` | Lỗi khi lệnh ghi bị từ chối vì không giải phóng được bộ nhớ | Với `noeviction` hoặc `volatile-*` không có key TTL |

Mô hình tư duy: **ba con số**. `maxmemory` là trần do bạn đặt; `used_memory` là thứ Redis so với trần (gồm dữ liệu và phần lớn chi phí phụ); `used_memory_rss` là thứ hệ điều hành và OOM killer nhìn thấy. RAM máy phải lớn hơn RSS cộng phần copy-on-write khi fork (bài 2.4).

## 3. Cơ chế hoạt động

Mục này đi từ chỗ bộ nhớ được dùng, qua cách Redis giải phóng khi đầy, tới những phần bộ nhớ nằm ngoài dữ liệu.

### 3.1 Redis dùng bộ nhớ vào đâu

`used_memory` gồm:

1. **Dữ liệu:** key, value, cùng chi phí cấu trúc cho mỗi key (mục trong bảng băm chính, object header, chuỗi động). Với key và value ngắn, chi phí cấu trúc có thể lớn hơn chính dữ liệu: một triệu key dạng `stats:views:product:1001` → số nguyên nhỏ tốn khoảng vài chục MB, phần lớn là overhead.
2. **Bảng TTL:** mỗi key có TTL thêm một mục trong bảng `expires`.
3. **Bảng băm khi rehash:** khi bảng băm chính lớn lên, Redis cấp phát bảng mới gấp đôi và chuyển dần; trong lúc đó tồn tại cả hai bảng.
4. **Output buffer và query buffer của client.**
5. **Replication backlog, output buffer của replica, AOF buffer.**
6. **Script Lua, Functions đã nạp.**

`used_memory_rss` là bộ nhớ thật process chiếm: bằng `used_memory` cộng phân mảnh, cộng bộ nhớ allocator giữ lại chưa trả hệ điều hành, cộng mã chương trình.

Một chi tiết quan trọng khi so với `maxmemory`: Redis **trừ** output buffer của replica và AOF buffer khỏi `used_memory` (để replication không làm eviction xoá dữ liệu), nhưng **tính** output buffer của client thường. Hệ quả ở mục 3.6.

**Hệ quả thực tế:** "dữ liệu của tôi 4 GB" không có nghĩa `maxmemory 4gb` là đủ; đo `used_memory` thật bằng dữ liệu mẫu (mục 4.2).

### 3.2 Vòng eviction khi chạm `maxmemory`

Trước khi thực thi một lệnh có thể làm tăng bộ nhớ (lệnh có cờ `denyoom` như `SET`, `HSET`, `LPUSH`; không gồm `GET`, `DEL`), Redis kiểm tra:

1. Bộ nhớ dùng (đã trừ các buffer ở mục 3.1) có vượt `maxmemory` không. Không thì chạy lệnh.
2. Vượt thì chạy vòng eviction theo policy: chọn key ứng viên (mục 3.3), xoá, kiểm tra lại, lặp tới khi xuống dưới trần.
3. Nếu policy là `noeviction`, hoặc là `volatile-*` mà không còn key nào có TTL, hoặc vòng eviction không giải phóng đủ, lệnh bị từ chối với lỗi `OOM command not allowed when used memory > 'maxmemory'`.
4. Lệnh đọc và lệnh xoá vẫn chạy bình thường khi đầy.

Xoá key trong eviction mặc định diễn ra trên luồng chính; key lớn bị evict có thể gây trễ. `lazyfree-lazy-eviction yes` chuyển việc giải phóng sang luồng nền (bài 2.1). Sơ đồ dưới cho thấy hai policy xử lý cùng một lệnh ghi khi đầy:

```flow
title: Lệnh ghi khi Redis đã chạm maxmemory: allkeys-lru xoá bớt, noeviction từ chối
actors: Ứng dụng, Redis, Vòng eviction
Ứng dụng -> Redis: SET catalog:product:9001 ... (4 KB) | used_memory đã bằng maxmemory.
Redis -> Vòng eviction: cần giải phóng ít nhất 4 KB | Kiểm tra trước khi chạy lệnh có cờ denyoom.
Vòng eviction -> Vòng eviction: lấy mẫu 5 key, đưa vào pool 16 ứng viên, chọn key lâu không dùng nhất | LRU xấp xỉ.
Vòng eviction --> Redis: xoá catalog:product:1777 (6 KB), evicted_keys + 1
Redis --> Ứng dụng: OK | Với allkeys-lru: ghi thành công, một key cache khác biến mất.
note: Cùng lệnh trên instance noeviction (redis-cart)
Ứng dụng -> Redis: HSET cart:user:42 sku-9 1
Redis -x Ứng dụng: OOM command not allowed when used memory > 'maxmemory' | Không xoá gì: ứng dụng phải xử lý lỗi.
Ứng dụng -> Redis: HGETALL cart:user:42 | Lệnh đọc vẫn chạy bình thường.
```

**Hệ quả thực tế:** `evicted_keys` tăng là bình thường với cache, là sự cố với dữ liệu không được mất; lỗi `OOM` là bình thường với `noeviction` khi đầy, ứng dụng phải có đường xử lý.

### 3.3 LRU và LFU xấp xỉ

Redis không giữ danh sách sắp xếp mọi key theo thời gian truy cập (tốn bộ nhớ và CPU). Thay vào đó:

1. Mỗi object có một trường 24 bit lưu **thời điểm truy cập gần nhất** (LRU) hoặc **bộ đếm tần suất cộng thời điểm giảm** (LFU).
2. Mỗi lần cần xoá, Redis **lấy mẫu** `maxmemory-samples` key (mặc định 5) và đưa vào một **pool 16 ứng viên** tốt nhất từ các lần lấy mẫu trước.
3. Xoá ứng viên tốt nhất trong pool (lâu không dùng nhất, hoặc tần suất thấp nhất).

Tăng `maxmemory-samples` lên 10 làm kết quả gần LRU thật hơn, đổi lại tốn CPU hơn mỗi lần evict.

**LFU** (Redis 4.0+) dùng bộ đếm 8 bit tăng theo **logarit** (`lfu-log-factor`, mặc định 10: cần khoảng một triệu lượt truy cập để chạm giá trị tối đa 255) và **giảm theo thời gian** (`lfu-decay-time`, mặc định 1 phút: mỗi phút không được truy cập, bộ đếm giảm). Key mới bắt đầu với bộ đếm 5 để không bị xoá ngay. LFU tốt hơn LRU khi có lượt quét một lần (job đọc toàn bộ sản phẩm một lần): với LRU, các key vừa quét được coi là "mới dùng" và đẩy key nóng thật ra ngoài; với LFU, một lần truy cập không đủ để vượt key được dùng thường xuyên.

`OBJECT IDLETIME key` (với policy LRU) và `OBJECT FREQ key` (với policy LFU) cho xem giá trị của từng key.

**Hệ quả thực tế:** cache có tập key nóng ổn định cùng các job quét định kỳ nên dùng `allkeys-lfu`; `redis-cli --hotkeys` cũng chỉ chạy khi policy là LFU (bài 4.1).

### 3.4 Khi `volatile-*` biến thành `noeviction`

`volatile-lru`, `volatile-lfu`, `volatile-random`, `volatile-ttl` chỉ chọn key **có TTL**. Nếu bộ nhớ đầy chủ yếu bởi key không có TTL, vòng eviction không tìm được ứng viên và Redis trả lỗi OOM giống `noeviction`. Đây là nguồn gốc sự cố thứ hai ở mục 1.1.

Ngược lại, với `allkeys-*`, key không có TTL vẫn có thể bị xoá: dữ liệu "cố định" (cấu hình, cờ tính năng) mà bạn tưởng không bao giờ mất sẽ mất khi cache đầy.

**Hệ quả thực tế:** không trộn dữ liệu có yêu cầu khác nhau trong một instance; nếu buộc phải trộn, mọi key cache phải có TTL và dùng `volatile-*`, kèm cảnh báo khi số key không TTL tăng.

### 3.5 Encoding: cùng dữ liệu, bộ nhớ khác nhau nhiều lần

Hash, list, set, sorted set nhỏ được lưu dạng **listpack**: một khối bộ nhớ liền, các phần tử nối tiếp nhau, không có con trỏ. Khi vượt ngưỡng, Redis chuyển sang cấu trúc đầy đủ (bảng băm, skiplist), tốn bộ nhớ hơn nhiều lần nhưng truy cập O(1)/O(log N) thay vì O(N). Ngưỡng mặc định Redis 7.x:

| Kiểu | Dạng nén | Ngưỡng chuyển (mặc định) |
|---|---|---|
| Hash | listpack | `hash-max-listpack-entries 128`, `hash-max-listpack-value 64` (byte) |
| Sorted set | listpack | `zset-max-listpack-entries 128`, `zset-max-listpack-value 64` |
| Set số nguyên | intset | `set-max-intset-entries 512` |
| Set nhỏ (7.2+) | listpack | `set-max-listpack-entries 128`, `set-max-listpack-value 64` |
| List | quicklist các node listpack | `list-max-listpack-size -2` (mỗi node tối đa 8 KB) |

Chuyển đổi chỉ theo một chiều: hash đã thành bảng băm không quay lại listpack khi bị xoá bớt phần tử. `OBJECT ENCODING key` cho biết encoding hiện tại.

**Hệ quả thực tế:** một triệu hash nhỏ (mỗi hash dưới 128 field ngắn) tốn ít bộ nhớ hơn đáng kể so với một triệu key string riêng; kỹ thuật "gom key vào hash theo bucket" ở mục 4.5 dựa trên điều này.

### 3.6 Phân mảnh và bộ nhớ ngoài dữ liệu

**Phân mảnh:** khi key bị xoá hoặc thay đổi kích thước, jemalloc giữ lại các khối trống để dùng sau. Sau một đợt xoá lớn (job dọn hàng triệu key), `used_memory` giảm nhưng `used_memory_rss` không giảm tương ứng. `mem_fragmentation_ratio` = RSS / `used_memory`:

- Khoảng 1,0–1,5: bình thường.
- Lớn hơn 1,5: phân mảnh đáng kể (hoặc `used_memory` rất nhỏ khiến tỉ lệ vô nghĩa).
- Nhỏ hơn 1,0: một phần bộ nhớ Redis bị **swap** ra đĩa, nghiêm trọng về độ trễ.

**Activedefrag** (cần jemalloc, Redis 4.0+, mặc định tắt) di chuyển dữ liệu sang khối liền để giải phóng trang trống, chạy trên luồng chính với giới hạn CPU (`active-defrag-cycle-min`, `active-defrag-cycle-max`) khi phân mảnh vượt ngưỡng (`active-defrag-threshold-lower`, mặc định 10%, và `active-defrag-ignore-bytes`, mặc định 100 MB). `MEMORY PURGE` yêu cầu jemalloc trả trang trống cho hệ điều hành.

**Output buffer của client:** kết quả chờ gửi tới client nằm trong output buffer trên Redis. Client đọc chậm (subscriber Pub/Sub chậm, `MONITOR`, client nhận kết quả `HGETALL` 200 MB qua mạng yếu) làm buffer phình. Vì output buffer client thường **được tính** vào bộ nhớ so với `maxmemory`, một client chậm có thể kích hoạt **eviction dữ liệu**. Sơ đồ dưới cho thấy chuỗi đó:

```flow
title: Một client đọc chậm làm Redis xoá dữ liệu cache
actors: Job xuất dữ liệu, Redis, Ứng dụng, Vòng eviction
Job xuất dữ liệu -> Redis: HGETALL catalog:all-prices (300 MB) | Client ở vùng khác, mạng chậm.
Redis -> Redis: dựng kết quả 300 MB vào output buffer của job | used_memory tăng 300 MB.
Ứng dụng -> Redis: SET catalog:product:1001 ... | Bộ nhớ đã vượt maxmemory vì buffer.
Redis -> Vòng eviction: giải phóng chỗ
Vòng eviction --> Redis: xoá hàng chục nghìn key cache | evicted_keys tăng vọt.
Redis --> Ứng dụng: OK | Tỉ lệ cache hit giảm mạnh, database chịu tải.
Redis -x Job xuất dữ liệu: buffer vượt giới hạn hoặc job đọc xong mới giải phóng
note: Redis 7.0+: maxmemory-clients giới hạn tổng bộ nhớ của client, ngắt client tốn nhất thay vì xoá dữ liệu
```

Các giới hạn: `client-output-buffer-limit normal 0 0 0` (mặc định không giới hạn cho client thường), `pubsub 32mb 8mb 60`, `replica 256mb 64mb 60`. Redis 7.0 thêm `maxmemory-clients` (mặc định 0, tắt): khi tổng bộ nhớ của mọi client vượt giới hạn, Redis ngắt client tốn nhiều nhất; client quan trọng có thể miễn bằng `CLIENT NO-EVICT on`.

**Hệ quả thực tế:** khi `evicted_keys` tăng đột biến mà dữ liệu không tăng, kiểm tra bộ nhớ client (`mem_clients_normal` trong `INFO memory`, cột `omem`/`tot-mem` trong `CLIENT LIST`) trước.

## 4. Sử dụng trong thực tế

Mục này áp dụng các cơ chế vào ba instance Redis của ShopNow.

### 4.1 Chọn policy cho từng instance

| Instance | Dữ liệu | Policy | Lý do |
|---|---|---|---|
| `redis-cache` | Cache sản phẩm, danh mục, trang | `allkeys-lfu` | Mọi key xoá được; tập key nóng ổn định; có job quét toàn danh mục mỗi đêm |
| `redis-session` | Session, OTP, rate limit (đều có TTL) | `volatile-lru` + cảnh báo key không TTL | Dữ liệu có TTL; nếu đầy thì xoá session ít hoạt động thay vì từ chối đăng nhập mới |
| `redis-cart` | Giỏ hàng, hàng đợi hẹn giờ, checkout | `noeviction` | Không được xoá âm thầm; thà lỗi rõ ràng và cảnh báo |

Cấu hình `redis-cache`:

```text
maxmemory 12gb                     # máy 16 GB, không persistence: chừa 4 GB cho RSS, phân mảnh, fork khi replica full sync
maxmemory-policy allkeys-lfu
maxmemory-samples 10               # gần LFU thật hơn, CPU còn dư
lazyfree-lazy-eviction yes         # giải phóng key bị evict ở luồng nền
activedefrag yes
maxmemory-clients 5%               # 7.0+: tổng bộ nhớ client tối đa 5% maxmemory
```

Với `redis-session`, quyết định quan trọng là `volatile-lru` **chỉ** an toàn nếu mọi key có TTL. ShopNow thêm cảnh báo khi `INFO keyspace` cho thấy số key không có TTL (`keys - expires`) lớn hơn 1.000.

### 4.2 Ước lượng dung lượng trước khi ra tính năng

Tính năng "sản phẩm vừa xem" (bài 1.2) sẽ có một list mỗi người dùng. Thay vì đoán, đo trên staging:

```bash
# Ghi 100.000 list mẫu đúng định dạng thật bằng script, rồi đo
redis-cli INFO memory | grep '^used_memory:'          # trước: 1203400112
# ... chạy script tạo dữ liệu mẫu ...
redis-cli INFO memory | grep '^used_memory:'          # sau:  1229871344
redis-cli MEMORY USAGE recent:user:42                 # (integer) 248
redis-cli OBJECT ENCODING recent:user:42              # "quicklist" (các node listpack)
```

Chênh lệch 26,5 MB cho 100.000 người dùng, tức khoảng 265 byte mỗi người (gồm cả key, list, mục TTL). Với 3 triệu người dùng hoạt động trong 30 ngày: khoảng 800 MB. Quyết định: đưa vào `redis-session` (có TTL 30 ngày) sau khi nâng `maxmemory` thêm 1 GB. Không dùng `MEMORY USAGE` một key rồi nhân lên mà không kiểm tra bằng `used_memory`, vì `MEMORY USAGE` với cấu trúc lớn chỉ lấy mẫu (`SAMPLES`, mặc định 5 phần tử) và bỏ qua chi phí bảng băm chính.

`redis-cli --memkeys` (Redis 6+) quét toàn bộ key, báo key tốn bộ nhớ nhất theo từng kiểu, chạy trên replica để không thêm tải cho master.

### 4.3 Đọc `INFO memory`

```text
used_memory:9663676416               # 9 GB: Redis cấp phát qua allocator
used_memory_human:9.00G
used_memory_rss:15032385536          # 14 GB: hệ điều hành thấy
used_memory_peak:12884901888         # đỉnh từng đạt: 12 GB
used_memory_dataset:9113676416       # dữ liệu, không tính overhead khởi động, buffer
mem_clients_normal:2147483           # output/query buffer của client thường
mem_replication_backlog:134217728
maxmemory:12884901888
maxmemory_policy:allkeys-lfu
mem_fragmentation_ratio:1.56
allocator_frag_ratio:1.48            # phân mảnh bên trong jemalloc
mem_allocator:jemalloc-5.3.0
active_defrag_running:0
```

Đọc ví dụ trên (số liệu minh hoạ): RSS 14 GB trong khi dữ liệu 9 GB, tỉ lệ phân mảnh 1,56. Đỉnh 12 GB cho thấy trước đó bộ nhớ từng lên cao rồi giảm (job xoá dữ liệu cũ), để lại khối trống. Hành động: bật `activedefrag` và theo dõi `active_defrag_running`, `mem_fragmentation_ratio` giảm dần; nếu không giảm sau vài giờ, cân nhắc failover sang replica (replica nạp dữ liệu từ đầu nên không phân mảnh) rồi khởi động lại node cũ.

### 4.4 `MEMORY DOCTOR` và `MEMORY STATS`

```bash
redis-cli MEMORY DOCTOR
# "Sam, I detected a few issues in this Redis instance memory implants:
#  * High total RSS: This instance has a memory fragmentation and RSS overhead greater than 1.4 ..."
redis-cli MEMORY STATS | head -40
```

`MEMORY DOCTOR` đưa ra chẩn đoán bằng lời cho các trường hợp phổ biến (phân mảnh cao, đỉnh bộ nhớ lớn hơn nhiều hiện tại, client buffer lớn). `MEMORY STATS` chia nhỏ bộ nhớ theo thành phần: `overhead.total`, `keys.count`, `keys.bytes-per-key`, `dataset.bytes`, bộ nhớ của từng database. Con số `keys.bytes-per-key` giúp nhận ra overhead: nếu dữ liệu thật mỗi key chỉ 10 byte mà `bytes-per-key` là 90, phần lớn bộ nhớ là chi phí cấu trúc, và gom key (mục 4.5) sẽ giảm đáng kể.

### 4.5 Giảm bộ nhớ: gom key nhỏ vào hash theo bucket

ShopNow có 20 triệu bộ đếm lượt xem `stats:views:product:<id>`, mỗi key một số nguyên nhỏ. Overhead mỗi key lớn hơn dữ liệu nhiều lần. Kỹ thuật bucket: gom 100 sản phẩm vào một hash, giữ mỗi hash dưới ngưỡng listpack.

```java
public void incrementView(long productId) {
    long bucket = productId / 100;                     // 100 sản phẩm mỗi hash: dưới 128 field
    String key = "stats:views:b:" + bucket;
    redis.opsForHash().increment(key, Long.toString(productId % 100), 1);
}

public long views(long productId) {
    Object v = redis.opsForHash().get("stats:views:b:" + (productId / 100), Long.toString(productId % 100));
    return v == null ? 0 : Long.parseLong((String) v);
}
```

Kết quả đo trên staging (số liệu minh hoạ): 20 triệu key string tốn khoảng 1,5 GB; 200.000 hash listpack chứa cùng dữ liệu tốn khoảng 250 MB. Đổi lại: không đặt TTL được cho từng sản phẩm (chỉ cho cả bucket), và field phải giữ ngắn (dưới `hash-max-listpack-value`). Nếu một bucket vượt 128 field (ví dụ do đổi công thức), nó chuyển sang bảng băm và mất lợi ích; test kiểm tra `OBJECT ENCODING` của vài bucket mẫu là `listpack`.

Các cách giảm khác, theo thứ tự hiệu quả thường gặp: đặt TTL đúng (xoá dữ liệu không ai đọc), lưu id thay vì cả object, JSON gọn (bỏ field null, tên field ngắn) hoặc định dạng nhị phân, nén value lớn (gzip value trên 1 KB, ghi cờ trong tiền tố), key ngắn hơn.

### 4.6 Giới hạn bộ nhớ của client

Để một job hay một client lỗi không làm evict dữ liệu:

```text
# redis.conf
client-output-buffer-limit normal 256mb 64mb 60   # client thường: ngắt nếu buffer > 256 MB, hoặc > 64 MB trong 60 giây
client-output-buffer-limit pubsub 32mb 8mb 60
maxmemory-clients 5%                               # 7.0+
```

Ứng dụng quan trọng (service đặt hàng) đặt `CLIENT NO-EVICT on` trên kết nối của mình để không bị ngắt khi `maxmemory-clients` chạm trần. Đặt giới hạn cho client thường có rủi ro: client hợp lệ nhận kết quả lớn có thể bị ngắt; đó lại là tín hiệu tốt để sửa lệnh (không ai nên nhận kết quả 256 MB từ Redis).

### 4.7 Ứng dụng xử lý lỗi OOM trên `redis-cart`

Với `noeviction`, khi đầy, lệnh ghi lỗi. Service giỏ hàng xử lý như một tình trạng có kế hoạch:

```java
public void addItem(long userId, String sku, int qty) {
    try {
        cart.addItem(userId, sku, qty);
    } catch (RedisSystemException e) {
        if (e.getMessage() != null && e.getMessage().contains("OOM")) {
            metrics.counter("redis.cart.oom").increment();        // cảnh báo ngay khi > 0
            throw new CartTemporarilyUnavailableException();       // 503 kèm Retry-After
        }
        throw e;
    }
}
```

Cảnh báo được đặt ở hai mức: `used_memory / maxmemory` vượt 80% (còn thời gian tăng `maxmemory` hoặc dọn dữ liệu) và bất kỳ lỗi OOM nào (đã có người dùng bị ảnh hưởng). Từ Redis 6.2, `INFO errorstats` có `errorstat_OOM` để đếm phía server.

### 4.8 Điều tra bộ nhớ tăng bất thường

Quy trình ShopNow dùng khi bộ nhớ một instance tăng nhanh hơn dự kiến:

1. **Dữ liệu hay không phải dữ liệu?** So `used_memory_dataset` với `used_memory`, xem `mem_clients_normal`, `mem_replication_backlog`. Tăng ở client thì sang bước 5.
2. **Số key hay kích thước key?** `INFO keyspace` theo thời gian: số key tăng thì tìm tiền tố đang tăng (lấy mẫu bằng `redis-cli --scan --count 1000 | head -10000 | cut -d: -f1-2 | sort | uniq -c | sort -rn`).
3. **Key không có TTL?** So `keys` và `expires`; lấy mẫu `TTL`.
4. **Big key?** `redis-cli --bigkeys`, `--memkeys` trên replica.
5. **Client?** `CLIENT LIST` sắp theo `tot-mem` hoặc `omem`; tìm client `cmd=monitor`, subscriber chậm, client nhận kết quả lớn.
6. **Phân mảnh?** RSS tăng mà `used_memory` không tăng: xem mục 4.3.

### 4.9 Kiểm chứng hành vi khi đầy trên staging

Chọn policy trên giấy chưa đủ; ShopNow chạy một bài kiểm tra "đổ đầy" trên staging trước mỗi thay đổi lớn về cấu hình bộ nhớ:

```bash
# 1. Hạ maxmemory xuống thấp để đầy nhanh
redis-cli CONFIG SET maxmemory 200mb
redis-cli CONFIG RESETSTAT

# 2. Ghi dữ liệu giả lập đúng tỉ lệ thật: 70% key cache có TTL, 30% key không TTL
redis-benchmark -t set -n 2000000 -r 1000000 -d 200 -q      # key ngẫu nhiên, value 200 byte

# 3. Quan sát
redis-cli INFO stats | grep -E 'evicted_keys|keyspace_hits|keyspace_misses'
redis-cli INFO errorstats
redis-cli --latency-history -i 5
```

Ba câu hỏi bài kiểm tra trả lời: eviction xoá đúng loại key mong muốn không (lấy mẫu `TTL` các key còn lại; với `volatile-lru`, mọi key không TTL phải còn nguyên), có lỗi OOM xuất hiện không và ứng dụng xử lý thế nào (chạy song song test tích hợp của service giỏ hàng), và độ trễ có tăng khi eviction chạy liên tục không (với `lazyfree-lazy-eviction yes` thì không đáng kể). Sau khi xong, trả `maxmemory` về giá trị cấu hình gốc bằng `CONFIG SET` hoặc khởi động lại với file cấu hình.

Bài kiểm tra này từng phát hiện một lỗi thật: service khuyến mãi ghi cờ chiến dịch không có TTL vào `redis-session`, nên khi đầy, `volatile-lru` xoá session trước trong khi cờ chiến dịch đã hết hạn nghiệp vụ vẫn nằm đó. Sửa bằng cách thêm TTL bằng thời gian chiến dịch cộng một ngày, và chuyển cờ cấu hình lâu dài sang database.

## 5. Bẫy thường gặp và sự cố

### 5.1 Session bị eviction xoá, người dùng bị đăng xuất

- **Triệu chứng:** đợt tăng đột biến người dùng bị đẩy về trang đăng nhập, trùng với lúc cache tăng.
- **Nguyên nhân:** session và cache chung instance `allkeys-lru`; cache đầy làm session ít hoạt động bị xoá.
- **Phát hiện:** `evicted_keys` tăng cùng thời điểm; log ứng dụng có session không tìm thấy với id hợp lệ.
- **Khắc phục:** tăng `maxmemory` tạm thời.
- **Phòng ngừa:** tách instance theo loại dữ liệu; cảnh báo `evicted_keys` trên instance không phải cache.

### 5.2 `OOM command not allowed` với `volatile-lru`

- **Triệu chứng:** lệnh ghi mới bị từ chối dù policy là LRU; `evicted_keys` không tăng.
- **Nguyên nhân:** phần lớn bộ nhớ là key không có TTL; `volatile-*` không có gì để xoá.
- **Phát hiện:** `INFO keyspace` cho thấy `expires` nhỏ hơn `keys` nhiều; lấy mẫu `TTL` thấy `-1`.
- **Khắc phục:** đặt TTL cho nhóm key sai bằng `SCAN` + `EXPIRE`; tăng `maxmemory`.
- **Phòng ngừa:** test kiểm tra mọi key có TTL (bài 1.1); cảnh báo số key không TTL.

### 5.3 RSS gấp đôi `used_memory` sau khi dọn dữ liệu

- **Triệu chứng:** sau job xoá 40% dữ liệu cũ, `used_memory` giảm 6 GB nhưng bộ nhớ hệ điều hành gần như không đổi; máy chủ sát RAM.
- **Nguyên nhân:** phân mảnh: jemalloc giữ các khối trống.
- **Phát hiện:** `mem_fragmentation_ratio` tăng lên trên 1,5; `MEMORY DOCTOR`.
- **Khắc phục:** bật `activedefrag`; `MEMORY PURGE`; hoặc failover sang replica và khởi động lại node cũ.
- **Phòng ngừa:** bật `activedefrag` từ đầu với dataset thay đổi nhiều; xoá dần thay vì xoá ồ ạt.

### 5.4 Client chậm làm cache bị evict hàng loạt

- **Triệu chứng:** tỉ lệ cache hit rơi từ 95% xuống 60% trong 10 phút, database tăng tải; dữ liệu không tăng.
- **Nguyên nhân:** job xuất dữ liệu đọc hash lớn qua mạng chậm, output buffer 2 GB được tính vào bộ nhớ, eviction xoá cache.
- **Phát hiện:** `mem_clients_normal` tăng vọt; `CLIENT LIST` thấy client `omem` lớn.
- **Khắc phục:** `CLIENT KILL` client đó.
- **Phòng ngừa:** `client-output-buffer-limit normal`, `maxmemory-clients`; job lớn chạy trên replica và đọc theo `HSCAN`.

### 5.5 Không đặt `maxmemory`, OOM killer giết Redis

- **Triệu chứng:** Redis biến mất, khởi động lại với dữ liệu từ bản lưu cuối; log kernel có OOM killer.
- **Nguyên nhân:** `maxmemory 0` (mặc định), dữ liệu tăng tới hết RAM máy.
- **Phát hiện:** `CONFIG GET maxmemory` trả `0`; `dmesg`.
- **Khắc phục:** khởi động lại với `maxmemory` phù hợp.
- **Phòng ngừa:** mọi instance đều có `maxmemory` trong cấu hình chuẩn; kiểm tra trong review cấu hình.

### 5.6 Eviction gây trễ vì xoá key lớn trên luồng chính

- **Triệu chứng:** đợt trễ 200–500 ms khi bộ nhớ chạm trần; `SLOWLOG` có các lệnh `SET` bình thường với thời gian lớn.
- **Nguyên nhân:** vòng eviction chọn trúng key lớn (hash vài trăm MB) và giải phóng nó đồng bộ trong lúc thực thi lệnh `SET` kích hoạt eviction.
- **Phát hiện:** `LATENCY LATEST` có sự kiện `eviction-del` hoặc `eviction-cycle`.
- **Khắc phục:** `CONFIG SET lazyfree-lazy-eviction yes`.
- **Phòng ngừa:** bật lazyfree cho eviction; tránh big key (bài 4.1).

## 6. Trade-off, so sánh và khi nào không dùng

| Câu hỏi | Lựa chọn | Đánh đổi |
|---|---|---|
| Cache thuần | `allkeys-lfu` hoặc `allkeys-lru` | LFU chống quét một lần tốt hơn; LRU đơn giản, phản ứng nhanh khi xu hướng đổi |
| Dữ liệu không được mất | `noeviction` | Ứng dụng phải xử lý lỗi OOM; cần cảnh báo sớm |
| Bắt buộc trộn dữ liệu | `volatile-*` | Mọi key cache phải có TTL; key không TTL làm đầy thành lỗi |
| Phân mảnh cao | `activedefrag` | Tốn CPU luồng chính trong giới hạn cấu hình |
| Giảm bộ nhớ nhiều key nhỏ | Gom vào hash listpack | Mất TTL từng phần tử, code phức tạp hơn |
| Client có thể chậm | `maxmemory-clients`, giới hạn buffer | Client hợp lệ nhận kết quả lớn có thể bị ngắt |

## 7. Vận hành production

| Metric | Cảnh báo khi | Ý nghĩa |
|---|---|---|
| `used_memory / maxmemory` | > 80% (dữ liệu quan trọng), > 95% kéo dài (cache) | Sắp đầy |
| `evicted_keys` (tốc độ) | > 0 trên instance không phải cache | Dữ liệu bị xoá âm thầm |
| `errorstat_OOM` | > 0 | Lệnh ghi bị từ chối |
| `mem_fragmentation_ratio` | > 1,5 kéo dài, hoặc < 1 | Phân mảnh, hoặc đang swap |
| `used_memory_rss` so với RAM máy | > 75% RAM | Nguy cơ OOM killer khi fork |
| `mem_clients_normal` | Tăng đột biến | Client chậm hoặc lệnh trả kết quả lớn |
| Số key không TTL (`keys - expires`) | Vượt ngưỡng trên instance `volatile-*` | Sắp thành `noeviction` |

Checklist: mọi instance có `maxmemory` và policy phù hợp với loại dữ liệu; RAM máy lớn hơn `maxmemory` đủ cho phân mảnh và copy-on-write; `lazyfree-lazy-eviction yes`; `activedefrag yes` với dataset thay đổi nhiều; giới hạn output buffer cho client thường; dashboard có cả `used_memory` và `used_memory_rss`; ước lượng bộ nhớ là bước bắt buộc trong review thiết kế tính năng mới dùng Redis.

## 8. Góc phỏng vấn

:::interview "`maxmemory` và eviction policy: chọn policy nào cho cache, cho session? Gặp `OOM command not allowed` thì xử lý ra sao?"
Cache thuần dùng `allkeys-lru` hoặc `allkeys-lfu` (LFU chịu được quét một lần tốt hơn). Session hoặc dữ liệu không được xoá âm thầm nên ở instance riêng: `noeviction` nếu không được mất, hoặc `volatile-lru` nếu mọi key có TTL và chấp nhận xoá session ít hoạt động. LRU/LFU là xấp xỉ bằng lấy mẫu `maxmemory-samples` key. Lỗi OOM xuất hiện khi policy là `noeviction` hoặc `volatile-*` mà không có key TTL để xoá: kiểm tra `INFO keyspace` (keys so với expires), đặt TTL cho key thiếu, tăng `maxmemory`, và tách dữ liệu khác loại.
:::

:::interview "Bộ nhớ Redis tăng bất thường (phân mảnh, output buffer, encoding): điều tra thế nào?"
Tách dữ liệu và không phải dữ liệu bằng `INFO memory`: `used_memory_dataset`, `mem_clients_normal`, backlog. RSS lớn hơn `used_memory` nhiều là phân mảnh (`mem_fragmentation_ratio`), xử lý bằng `activedefrag` hoặc khởi động lại qua failover; tỉ lệ dưới 1 là swap. Buffer client tăng thì `CLIENT LIST` theo `omem`/`tot-mem`, giới hạn bằng `client-output-buffer-limit` và `maxmemory-clients`. Dữ liệu tăng thì xem số key, tiền tố, key không TTL, big key bằng `--bigkeys`/`--memkeys`, và encoding bằng `OBJECT ENCODING` (cấu trúc vượt ngưỡng listpack tốn bộ nhớ hơn nhiều).
:::

## Key takeaways

- Luôn đặt `maxmemory` và chọn policy theo loại dữ liệu; tách instance cache khỏi dữ liệu không được mất.
- `volatile-*` thành `noeviction` khi không còn key có TTL; `allkeys-*` có thể xoá cả dữ liệu tưởng cố định.
- LRU/LFU là xấp xỉ bằng lấy mẫu; LFU chịu quét một lần tốt hơn và cần cho `--hotkeys`.
- RSS khác `used_memory` vì phân mảnh; tỉ lệ dưới 1 là swap; bật `activedefrag` khi dữ liệu thay đổi nhiều.
- Output buffer client được tính vào bộ nhớ và có thể gây eviction; giới hạn bằng buffer limit và `maxmemory-clients`.
