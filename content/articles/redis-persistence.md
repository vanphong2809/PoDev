---
id: art-redis-persistence
slug: redis-persistence
title: "Persistence trong Redis: RDB, AOF, fork và mất bao nhiêu dữ liệu"
summary: "RDB snapshot và fork copy-on-write, AOF với các mức fsync, AOF rewrite và multi-part AOF, khởi động lại mất bao lâu, cấu hình theo mức chịu mất dữ liệu, kernel và các sự cố như fork treo, OOM killer, MISCONF."
topic: redis
subtopic: "Persistence"
level: intermediate
readTimeMin: 26
tags: [redis, persistence, rdb, aof, fork, copy-on-write, fsync, backup]
updatedAt: 2026-11-13
relatedQuestions: [q-redis-03, q-redis-19]
relatedArticles: [redis-fundamentals, redis-performance-internals, redis-replication-sentinel, redis-memory-eviction, redis-production-incidents]
---

Redis giữ dữ liệu trong RAM, nhưng có hai cơ chế ghi xuống đĩa để không mất trắng khi khởi động lại. Chọn sai cấu hình dẫn tới hai kiểu sự cố đối lập: mất giỏ hàng của khách sau một lần restart, hoặc Redis đột nhiên trễ vài trăm mili giây mỗi lần lưu, thậm chí bị hệ điều hành giết vì hết bộ nhớ. Bài này giải thích RDB và AOF chạy thế nào, mỗi cấu hình mất tối đa bao nhiêu dữ liệu, và cách vận hành chúng an toàn.

## 1. Tổng quan: persistence là gì và tại sao cần

Mục này phân loại dữ liệu ShopNow trong Redis theo mức độ chịu mất, vì đó là thứ quyết định cấu hình persistence.

### 1.1 Vấn đề cần giải quyết

ShopNow có ba loại dữ liệu trong Redis: cache sản phẩm (mất thì nạp lại từ database), session đăng nhập (mất thì người dùng phải đăng nhập lại), và giỏ hàng (chỉ lưu trong Redis, mất là mất). Ban đầu một Redis duy nhất chạy với cấu hình mặc định của image Docker. Một lần node Kubernetes khởi động lại, Redis lên lại với dữ liệu từ bản snapshot cách đó 47 phút: 47 phút giỏ hàng mới biến mất.

Đội bật AOF với `appendfsync always` để "không bao giờ mất". Tuần sau, độ trễ ghi tăng gấp nhiều lần vì mỗi lệnh ghi phải chờ đĩa, và đĩa mạng của cloud có độ trễ fsync vài mili giây. Cùng lúc, cứ mỗi lần Redis lưu snapshot, API lại có một đợt trễ 300 ms.

### 1.2 Persistence là gì

**Persistence** là cơ chế Redis ghi dữ liệu trong RAM ra đĩa để khôi phục khi khởi động lại. Redis có hai cách bổ sung cho nhau:

- **RDB** (Redis Database file): chụp toàn bộ dữ liệu tại một thời điểm thành một file nhị phân gọn.
- **AOF** (Append Only File): ghi lại từng lệnh ghi theo thứ tự, khởi động lại thì chạy lại các lệnh đó.

Hình dung một **cuốn sổ kế toán**: RDB là bản photo toàn bộ sổ vào cuối mỗi ngày, nhỏ gọn nhưng mất mọi thứ ghi sau lần photo; AOF là nhật ký ghi từng giao dịch ngay khi xảy ra, đầy đủ hơn nhưng dày lên nhanh và phải định kỳ chép lại cho gọn.

### 1.3 Dùng để làm gì

- Khởi động lại Redis (nâng cấp, sự cố) mà không mất trắng dữ liệu.
- Sao lưu định kỳ và khôi phục sang máy khác (file RDB).
- Giảm tải database khi Redis restart: cache được nạp lại từ đĩa thay vì trống rỗng.
- Đồng bộ replica mới (full sync dùng định dạng RDB, bài 3.1).

### 1.4 Vì sao chọn cấu hình nào (và khi nào không cần)

| Cấu hình | Mất tối đa khi Redis chết | Ảnh hưởng hiệu năng | Hợp với |
|---|---|---|---|
| Tắt hết | Toàn bộ | Không | Cache thuần, có replica hoặc chấp nhận nạp lại |
| Chỉ RDB | Từ lần snapshot cuối (vài phút tới vài giờ) | Fork định kỳ | Cache muốn khởi động ấm, dữ liệu tạm |
| AOF `everysec` (+ RDB preamble) | Khoảng 1 giây (có thể tới 2 giây) | Ghi đĩa liên tục, fork khi rewrite | Session, giỏ hàng, hàng đợi |
| AOF `always` | Gần như không (lệnh đã trả OK đều đã fsync) | Mỗi lệnh ghi chờ fsync | Hiếm khi đáng; cân nhắc database thay thế |

Khi nào **không** cần persistence: Redis chỉ làm cache và database chịu được tải khi cache trống (đã kiểm chứng), hoặc dữ liệu đã có bản sao bền ở nơi khác. Khi nào persistence **không đủ**: dữ liệu không được mất dù một giao dịch; Redis là bất đồng bộ ở nhiều lớp (replication, fsync), nên nguồn sự thật nên là database.

### 1.5 Bài viết này đi qua những gì

- RDB: fork, copy-on-write, chi phí bộ nhớ và độ trễ.
- AOF: ba mức fsync, rewrite, multi-part AOF từ Redis 7.0.
- Khởi động lại: nạp file nào, mất bao lâu.
- Cấu hình cho từng loại dữ liệu, kernel, sao lưu và khôi phục.
- Sáu sự cố persistence hay gặp.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| RDB | File snapshot nhị phân toàn bộ dataset | `dump.rdb` |
| `BGSAVE` | Lưu RDB ở nền bằng process con | Chạy tự động theo `save` |
| fork | Lời gọi hệ điều hành tạo process con chia sẻ bộ nhớ với cha | Process con ghi RDB |
| Copy-on-write (COW) | Trang nhớ chỉ bị sao chép khi một bên sửa nó | Ghi nhiều trong lúc `BGSAVE` làm tốn thêm RAM |
| AOF | File ghi nối các lệnh ghi | `appendonly yes` |
| fsync | Ép hệ điều hành ghi dữ liệu từ bộ đệm xuống đĩa thật | `appendfsync everysec` |
| AOF rewrite | Viết lại AOF thành dạng gọn nhất từ dữ liệu hiện tại | `BGREWRITEAOF` |
| Multi-part AOF | AOF chia thành file base, file tăng dần và manifest (7.0+) | Thư mục `appendonlydir` |
| `MISCONF` | Lỗi Redis từ chối ghi vì lần lưu RDB gần nhất thất bại | Đĩa đầy |
| `vm.overcommit_memory` | Tham số kernel quyết định có cho cấp phát vượt RAM | Nên đặt `1` cho Redis |

Mô hình tư duy: **mọi cơ chế persistence đều đánh đổi giữa "mất bao nhiêu" và "trễ bao nhiêu"**. Ghi đĩa thường xuyên hơn thì mất ít hơn nhưng tốn đĩa và độ trễ hơn; fork để chụp nhanh thì không chặn lâu nhưng tốn RAM.

## 3. Cơ chế hoạt động

Mục này đi theo từng cơ chế, kèm hệ quả với bộ nhớ và độ trễ.

### 3.1 RDB: chụp nhanh bằng fork

RDB được tạo khi có lệnh `BGSAVE` hoặc khi điều kiện `save` thoả. Từ Redis 7.0, cấu hình mặc định tương đương `save 3600 1 300 100 60 10000`: lưu nếu trong 3600 giây có ít nhất 1 thay đổi, hoặc 300 giây có 100 thay đổi, hoặc 60 giây có 10.000 thay đổi (image Docker chính thức không kèm file cấu hình nên dùng mặc định này; bản đóng gói của từng hệ điều hành có thể khác). Các bước:

1. Luồng chính gọi `fork()`. Hệ điều hành tạo process con có **cùng không gian bộ nhớ** với process cha; dữ liệu không bị sao chép ngay, chỉ **page table** (bảng ánh xạ trang nhớ) được sao chép. Trong lúc đó luồng chính bị dừng.
2. Process con duyệt toàn bộ dữ liệu, ghi ra file tạm `temp-<pid>.rdb`, `fsync`, rồi đổi tên đè lên `dump.rdb` (đổi tên là nguyên tử, nên file cũ luôn hợp lệ tới khi file mới hoàn chỉnh).
3. Trong lúc con ghi, process cha tiếp tục phục vụ lệnh. Mỗi khi cha **sửa** một trang nhớ, kernel sao chép trang đó trước (copy-on-write) để con vẫn thấy dữ liệu đúng thời điểm fork.
4. Con kết thúc, báo kết quả cho cha; `INFO persistence` cập nhật `rdb_last_bgsave_status`.

Sơ đồ dưới cho thấy luồng `BGSAVE` và nơi chi phí xuất hiện:

```flow
title: BGSAVE: fork, process con ghi file, process cha vẫn nhận lệnh
actors: Client, Redis (process cha), Kernel, Process con
Redis (process cha) -> Kernel: fork() | Luồng chính dừng trong lúc sao chép page table.
Kernel --> Redis (process cha): xong sau 120 ms (dataset 12 GB) | Client chờ trong khoảng này (số liệu minh hoạ).
Kernel -> Process con: process con dùng chung trang nhớ với cha
Process con -> Process con: duyệt dữ liệu, ghi temp-xxx.rdb | Mất vài chục giây tới vài phút.
Client -> Redis (process cha): HSET cart:user:42 sku-9 1 | Cha vẫn phục vụ bình thường.
Redis (process cha) -> Kernel: sửa trang nhớ chứa cart:user:42 | Copy-on-write: kernel sao chép trang trước khi sửa.
Process con -> Process con: fsync rồi rename thành dump.rdb | File cũ vẫn hợp lệ tới lúc này.
Process con --> Redis (process cha): kết thúc, trạng thái ok
note: RAM tăng thêm đúng bằng số trang bị sửa trong lúc con đang ghi
```

**Hệ quả thực tế:** RDB rẻ khi chạy (process con làm), nhưng có hai chi phí ẩn: luồng chính dừng lúc fork, và RAM có thể tăng tới gần gấp đôi nếu dữ liệu bị ghi nhiều trong lúc lưu. Máy chạy Redis phải chừa RAM cho việc này.

### 3.2 Chi phí của fork: độ trễ, bộ nhớ, kernel

Thời gian fork tỉ lệ với kích thước page table, tức là với lượng RAM Redis dùng. Trên máy ảo hiện đại thường vài mili giây tới vài chục mili giây mỗi GB; trên một số loại ảo hoá cũ có thể chậm hơn nhiều. Redis ghi thời gian fork gần nhất ở `latest_fork_usec` (`INFO stats`) và sự kiện `fork` trong latency monitor.

Ba thiết lập hệ điều hành ảnh hưởng trực tiếp:

- **`vm.overcommit_memory`**: mặc định Linux là `0` (heuristic). Khi Redis dùng 12 GB trên máy 16 GB, kernel có thể từ chối `fork()` vì về lý thuyết process con có thể cần thêm 12 GB. Redis ghi log `Can't save in background: fork: Cannot allocate memory`. Redis khuyến nghị `vm.overcommit_memory = 1` và cảnh báo lúc khởi động nếu chưa đặt.
- **Transparent Huge Pages (THP)**: khi bật, trang nhớ 2 MB thay vì 4 KB; copy-on-write phải sao chép cả trang 2 MB chỉ vì sửa vài byte, làm RAM và độ trễ tăng vọt sau fork. Redis khuyến nghị tắt (`never` hoặc `madvise`) và cũng cảnh báo khi khởi động.
- **Swap:** nếu RAM không đủ cho copy-on-write, hệ điều hành đẩy trang ra swap hoặc OOM killer giết process có bộ nhớ lớn nhất, thường chính là Redis.

**Hệ quả thực tế:** đặt `maxmemory` thấp hơn RAM máy đủ nhiều (thường để lại 30–50% với dataset ghi nhiều và có persistence), cấu hình kernel trước khi chạy production, và theo dõi `latest_fork_usec`.

### 3.3 AOF: ghi từng lệnh, chọn mức fsync

Khi `appendonly yes`, mỗi lệnh ghi được xử lý như sau:

1. Lệnh thực thi trong RAM.
2. Lệnh được nối vào **AOF buffer** trong bộ nhớ (định dạng RESP).
3. Trước khi quay lại vòng event loop, Redis gọi `write()` đẩy buffer vào **page cache của hệ điều hành**. Lúc này dữ liệu sống sót nếu Redis crash, nhưng **chưa** sống sót nếu máy mất điện.
4. `fsync()` ép page cache xuống đĩa theo `appendfsync`:
   - `always`: fsync sau mỗi vòng event loop trước khi trả kết quả cho client. An toàn nhất, chậm nhất.
   - `everysec` (mặc định): một luồng nền fsync mỗi giây. Mất tối đa khoảng 1 giây khi mất điện.
   - `no`: để hệ điều hành tự quyết (thường khoảng 30 giây trên Linux).

Sơ đồ dưới cho thấy với `everysec`, dữ liệu nằm ở đâu tại mỗi thời điểm và mất điện thì mất phần nào:

```flow
title: AOF everysec: lệnh đã OK nhưng chưa xuống đĩa thì mất khi mất điện
actors: Client, Redis (luồng chính), Page cache OS, Đĩa
Client -> Redis (luồng chính): HSET cart:user:42 sku-9 1 | Thực thi trong RAM, nối vào AOF buffer.
Redis (luồng chính) -> Page cache OS: write() | Trước khi trả kết quả: sống sót nếu chỉ Redis crash.
Redis (luồng chính) --> Client: OK
Page cache OS -> Đĩa: fsync bởi luồng nền (mỗi giây) | Từ đây sống sót cả khi mất điện.
Client -> Redis (luồng chính): HSET cart:user:77 sku-3 2 | Lệnh mới, đã write() vào page cache.
Redis (luồng chính) --> Client: OK
Page cache OS -x Đĩa: mất điện trước lần fsync kế tiếp | Lệnh của user 77 mất dù client đã nhận OK.
note: Nếu fsync nền chậm hơn 2 giây, luồng chính tạm dừng write() để giới hạn phần có thể mất
```

Chi tiết quan trọng của `everysec`: nếu đĩa chậm và lần fsync trước chưa xong, Redis hoãn `write()` tới tối đa 2 giây rồi mới ghi tiếp (log: `Asynchronous AOF fsync is taking too long (disk is busy?)`). Vì vậy đĩa chậm vẫn có thể làm luồng chính chậm theo, và phần dữ liệu có thể mất trong trường hợp xấu là khoảng 2 giây.

**Hệ quả thực tế:** `everysec` là lựa chọn cân bằng cho hầu hết dữ liệu cần giữ; đặt AOF trên đĩa riêng, không dùng chung với ứng dụng ghi log nặng.

### 3.4 AOF rewrite và multi-part AOF

AOF chỉ ghi nối nên dài mãi: một bộ đếm `INCR` 1 triệu lần là 1 triệu dòng, dù trạng thái chỉ là một số. **AOF rewrite** tạo AOF mới gọn nhất từ dữ liệu hiện tại:

1. Điều kiện tự động: AOF lớn hơn `auto-aof-rewrite-min-size` (mặc định 64 MB) và đã tăng `auto-aof-rewrite-percentage` (mặc định 100%) so với sau lần rewrite trước; hoặc gọi `BGREWRITEAOF`.
2. Redis fork; process con ghi dữ liệu hiện tại thành **file base**. Với `aof-use-rdb-preamble yes` (mặc định), file base có định dạng RDB, nhỏ và nạp nhanh.
3. Từ Redis 7.0 (**multi-part AOF**), trong lúc con ghi, process cha ghi lệnh mới vào một **file incr mới**; khi xong, Redis cập nhật **file manifest** để trỏ tới base mới cùng file incr, rồi xoá file cũ. Mọi file nằm trong thư mục `appenddirname` (mặc định `appendonlydir`).
4. Trước Redis 7.0, process cha phải giữ lệnh mới trong buffer bộ nhớ và chép sang file mới khi kết thúc, tốn thêm RAM và một khoảng dừng cuối.

**Hệ quả thực tế:** rewrite cũng dùng fork, nên mọi chi phí ở mục 3.2 áp dụng cho cả AOF; cấu hình RDB + AOF có thể fork hai lần ở hai thời điểm khác nhau.

### 3.5 Khởi động lại: nạp gì, mất bao lâu

Khi khởi động:

1. Có AOF (`appendonly yes`) thì nạp AOF theo manifest và bỏ qua RDB; không thì nạp `dump.rdb`.
2. Trong lúc nạp, Redis trả lỗi `LOADING` cho lệnh; RDB nạp nhanh hơn nhiều so với chạy lại lệnh AOF thuần.
3. AOF bị cắt cụt ở cuối (mất điện giữa lúc ghi) được bỏ qua phần dở nhờ `aof-load-truncated yes` (mặc định); lỗi ở giữa file thì cần `redis-check-aof --fix`.

**Hệ quả thực tế:** đo thời gian nạp với dataset thật trên staging; đó là khoảng thời gian service không dùng được Redis khi restart, và ứng dụng phải chịu được (đường lui, readiness probe chờ `LOADING` kết thúc).

### 3.6 Persistence và replication

Persistence và replication liên quan chặt:

- Replica mới hoặc mất kết nối lâu nhận **full sync** dưới định dạng RDB (qua đĩa hoặc gửi thẳng qua mạng với `repl-diskless-sync`), nên master luôn có thể fork vì replication kể cả khi tắt RDB.
- **Master tắt persistence và tự khởi động lại** là cấu hình nguy hiểm được tài liệu Redis cảnh báo: master lên lại với dataset rỗng, replica kết nối lại và đồng bộ theo master, **xoá sạch** dữ liệu của chính mình. Nếu tắt persistence trên master, phải tắt tự khởi động lại, hoặc để Sentinel failover sang replica trước khi master cũ quay lại.

**Hệ quả thực tế:** quyết định persistence cho cả cụm, không cho từng node riêng lẻ; một mẫu phổ biến là bật persistence trên replica và tắt trên master để master không phải fork, kèm điều kiện ở trên.

## 4. Sử dụng trong thực tế

Mục này cấu hình persistence cho ba loại dữ liệu của ShopNow, kèm kernel, giám sát và sao lưu.

### 4.1 Tách Redis theo mức chịu mất dữ liệu

Bước quan trọng nhất không phải tham số mà là **không trộn dữ liệu khác nhau trong một instance**. ShopNow tách:

| Instance | Dữ liệu | Persistence | `maxmemory-policy` |
|---|---|---|---|
| `redis-cache` | Cache sản phẩm, danh mục | Tắt (hoặc RDB thưa để khởi động ấm) | `allkeys-lru` |
| `redis-session` | Session, OTP, rate limit | AOF `everysec` | `volatile-lru` |
| `redis-cart` | Giỏ hàng, hàng đợi hẹn giờ | AOF `everysec` + RDB, replica, sao lưu | `noeviction` |

Lý do: cache cần eviction và không cần persistence; giỏ hàng cần persistence và **không được** bị eviction xoá. Một instance chung buộc phải chọn một policy và một cấu hình persistence cho cả hai.

### 4.2 Cấu hình cho từng instance

Cấu hình `redis-cart`, mỗi dòng có lý do:

```text
# redis-cart.conf (Redis 7.x)
appendonly yes
appendfsync everysec               # mất tối đa khoảng 1–2 giây khi mất điện
aof-use-rdb-preamble yes           # base AOF dạng RDB: nạp nhanh
auto-aof-rewrite-percentage 100
auto-aof-rewrite-min-size 256mb    # dataset vài GB: tránh rewrite quá thường xuyên
save 3600 1 300 100                # RDB cho sao lưu, không cần dày
stop-writes-on-bgsave-error yes    # thà từ chối ghi còn hơn chạy tiếp mà không lưu được
maxmemory 10gb                     # máy 16 GB: chừa RAM cho copy-on-write
maxmemory-policy noeviction
dir /data
```

Cấu hình `redis-cache` tắt hẳn persistence:

```text
# redis-cache.conf
save ""                            # tắt RDB tự động
appendonly no
maxmemory 12gb
maxmemory-policy allkeys-lru
```

Với `redis-cache`, `maxmemory` có thể sát RAM hơn vì không fork định kỳ (vẫn có thể fork khi replica cần full sync, nên vẫn chừa một khoảng). Kiểm chứng sau khi áp dụng: `CONFIG GET appendonly`, `CONFIG GET save`, và `INFO persistence` cho thấy `aof_enabled:1` trên `redis-cart`.

### 4.3 Cấu hình kernel và container

Trên máy ảo hoặc node chạy Redis:

```bash
# Cho phép fork dù về lý thuyết có thể vượt RAM
sysctl -w vm.overcommit_memory=1
echo 'vm.overcommit_memory = 1' >> /etc/sysctl.d/99-redis.conf

# Tắt Transparent Huge Pages
echo never > /sys/kernel/mm/transparent_hugepage/enabled

# Kiểm tra cảnh báo lúc khởi động
grep -E 'overcommit|Transparent Huge' /var/log/redis/redis-server.log
```

Trên Kubernetes, `vm.overcommit_memory` là sysctl cấp node, không đặt được an toàn từ pod thông thường; cần cấu hình node pool (hoặc DaemonSet có quyền đặc biệt). Giới hạn bộ nhớ của container (`resources.limits.memory`) phải lớn hơn `maxmemory` cộng phần copy-on-write, nếu không cgroup sẽ giết Redis lúc fork, triệu chứng giống hệt OOM killer nhưng không có log kernel trên máy chủ.

### 4.4 Đọc `INFO persistence`

Các trường cần theo dõi và cảnh báo:

```bash
redis-cli INFO persistence | grep -E 'loading:|rdb_last_bgsave_status|rdb_last_save_time|aof_enabled|aof_last_write_status|aof_last_bgrewrite_status|aof_delayed_fsync'
redis-cli INFO stats | grep latest_fork_usec
```

- `rdb_last_bgsave_status:err` hoặc `aof_last_write_status:err`: lưu thất bại; với `stop-writes-on-bgsave-error yes`, ghi sẽ bị từ chối với `MISCONF`.
- `rdb_last_save_time`: Unix time của lần lưu thành công gần nhất; cảnh báo nếu cũ hơn ngưỡng (ví dụ 2 giờ).
- `aof_delayed_fsync`: số lần luồng chính phải chờ fsync nền chậm; tăng đều là dấu hiệu đĩa không theo kịp.
- `latest_fork_usec`: thời gian fork gần nhất; cảnh báo nếu vượt 100 ms.

### 4.5 Sao lưu và khôi phục

File RDB là bản sao lưu tự chứa, chép sang máy khác dùng được ngay. ShopNow sao lưu từ **replica** để không thêm fork cho master:

```bash
#!/usr/bin/env bash
set -euo pipefail
HOST=redis-cart-replica.shopnow.internal
BEFORE=$(redis-cli -h "$HOST" LASTSAVE)
redis-cli -h "$HOST" BGSAVE
until [ "$(redis-cli -h "$HOST" LASTSAVE)" -gt "$BEFORE" ]; do sleep 2; done
FILE="redis-cart-$(date +%Y%m%d-%H%M).rdb"
cp /data/dump.rdb "/backup/$FILE"          # chạy trên máy replica hoặc sidecar có mount /data
aws s3 cp "/backup/$FILE" "s3://shopnow-backup/redis/$FILE"
```

`LASTSAVE` tăng nghĩa là lần `BGSAVE` vừa gọi đã xong. Khôi phục: dừng Redis, đặt file vào `dir` với tên `dbfilename`, **tắt `appendonly` tạm thời** (nếu không Redis nạp AOF và bỏ qua RDB), khởi động, kiểm tra dữ liệu, rồi `CONFIG SET appendonly yes` để Redis tạo AOF mới từ dữ liệu hiện tại. Lịch kiểm tra khôi phục hằng tháng trên staging là phần bắt buộc: bản sao lưu chưa từng khôi phục thử thì chưa chắc dùng được.

### 4.6 Đo mất dữ liệu và thời gian khởi động

Hai con số cần có trong tài liệu vận hành, đo trên staging với dataset cỡ thật:

```bash
# Thời gian nạp: khởi động lại và đo tới khi hết LOADING
docker restart redis-cart-staging
start=$(date +%s)
until redis-cli -h redis-cart-staging PING 2>/dev/null | grep -q PONG; do sleep 1; done
echo "Nạp xong sau $(( $(date +%s) - start )) giây"

# Mất dữ liệu: ghi bộ đếm liên tục, kill -9 giữa chừng, so sánh
redis-cli -h redis-cart-staging INCR test:counter   # chạy trong vòng lặp từ một client khác
```

Với AOF `everysec`, `kill -9` process Redis (không phải mất điện) thường không mất gì vì dữ liệu đã ở page cache; để thử kịch bản mất điện cần tắt máy ảo đột ngột. Kết quả đo ở ShopNow (số liệu minh hoạ): `redis-cart` 6 GB nạp trong khoảng 40 giây; ứng dụng phải chịu được 40 giây đó bằng cách trả "giỏ hàng tạm thời không khả dụng" thay vì lỗi 500.

### 4.7 Dịch vụ managed

Trên dịch vụ managed, bạn thường không chỉnh trực tiếp `appendfsync` hay kernel. Ví dụ ElastiCache cung cấp snapshot tự động (RDB) và replication đa vùng sẵn sàng; AWS MemoryDB ghi mọi thay đổi vào một transaction log bền đa AZ trước khi trả kết quả, đổi lại độ trễ ghi cao hơn Redis thường. Câu hỏi khi chọn dịch vụ vẫn giống bài này: mất tối đa bao nhiêu, khôi phục mất bao lâu, và ai chịu chi phí bộ nhớ khi snapshot (dịch vụ thường khuyến nghị chừa một phần bộ nhớ dự phòng, ví dụ tham số `reserved-memory-percent` của ElastiCache). Ghi các con số này vào tài liệu kiến trúc cùng lý do chọn, để lần thay đổi dịch vụ sau có cơ sở so sánh.

### 4.8 Persistence trên replica, master không fork định kỳ

Với `redis-cart` 10 GB, đợt trễ fork mỗi lần lưu RDB vẫn thấy được trên biểu đồ độ trễ. ShopNow chuyển việc lưu sang replica, giữ master nhẹ nhất có thể:

```text
# master
save ""
appendonly no

# replica
replicaof redis-cart-master.shopnow.internal 6379
appendonly yes
appendfsync everysec
save 3600 1 300 100
```

Cấu hình này chỉ an toàn khi đủ ba điều kiện, vì master không có gì trên đĩa:

1. **Master không được tự khởi động lại** trước khi Sentinel kịp failover (mục 3.6 và sự cố 5.4). Trên Kubernetes, điều này mâu thuẫn với hành vi mặc định của pod; nhiều đội vì thế chọn bật AOF ngay trên master và chấp nhận chi phí, hoặc dùng operator Redis có xử lý trường hợp này.
2. **Có ít nhất một replica luôn kết nối** và độ trễ replication nhỏ (theo dõi `master_repl_offset` của master so với `slave_repl_offset` của replica trong `INFO replication`). Dữ liệu chưa kịp sang replica vẫn mất khi master chết; đây là giới hạn của replication bất đồng bộ (bài 3.1).
3. **Sentinel được cấu hình để không nâng một replica trống**: khi tất cả node cùng khởi động lại (mất điện cả vùng), node nào có AOF mới nhất phải được ưu tiên. Thực hành đơn giản là để `replica-priority` của replica có persistence thấp hơn (được ưu tiên hơn) node không có persistence.

Kiểm chứng trên staging bằng kịch bản: ghi liên tục, `kill -9` master, xác nhận Sentinel nâng replica, so sánh bộ đếm trước và sau để biết lượng dữ liệu mất thực tế. Nếu đội không tự tin với điều kiện 1, cấu hình đơn giản hơn là AOF `everysec` trên cả master và replica, chừa RAM cho fork, và chia shard để mỗi instance đủ nhỏ.

## 5. Bẫy thường gặp và sự cố

### 5.1 Đợt trễ định kỳ do fork

- **Triệu chứng:** cứ 5–15 phút API có một đợt trễ 200–400 ms; `SLOWLOG` không có gì.
- **Nguyên nhân:** `BGSAVE` theo `save` trên dataset 20 GB; fork mất hàng trăm ms, nặng hơn khi bật THP.
- **Phát hiện:** `LATENCY LATEST` có sự kiện `fork`; `latest_fork_usec` lớn; thời điểm trùng `rdb_last_save_time`.
- **Khắc phục:** tắt THP, giãn `save`, hoặc chuyển persistence sang replica.
- **Phòng ngừa:** giữ mỗi instance ở kích thước vừa phải (chia shard), cảnh báo `latest_fork_usec`.

### 5.2 OOM killer giết Redis khi lưu

- **Triệu chứng:** Redis biến mất, khởi động lại với dữ liệu cũ; log kernel có `Out of memory: Killed process ... (redis-server)`.
- **Nguyên nhân:** `maxmemory` gần bằng RAM, ghi nhiều trong lúc `BGSAVE`, copy-on-write làm tổng bộ nhớ vượt RAM.
- **Phát hiện:** `dmesg`, sự kiện OOMKilled của Kubernetes; `used_memory_peak` gần giới hạn.
- **Khắc phục:** tăng RAM hoặc giảm `maxmemory`, tạm tắt RDB trên master.
- **Phòng ngừa:** chừa RAM cho copy-on-write, `vm.overcommit_memory=1`, tắt THP, giới hạn container lớn hơn `maxmemory` đủ nhiều.

### 5.3 `MISCONF` khi đĩa đầy

- **Triệu chứng:** mọi lệnh ghi lỗi `MISCONF Redis is configured to save RDB snapshots, but it's currently unable to persist to disk`; lệnh đọc vẫn chạy.
- **Nguyên nhân:** đĩa đầy (log ứng dụng, file RDB cũ), `BGSAVE` thất bại, `stop-writes-on-bgsave-error yes` chặn ghi.
- **Phát hiện:** `INFO persistence` thấy `rdb_last_bgsave_status:err`; log Redis có lỗi ghi file.
- **Khắc phục:** giải phóng đĩa, `BGSAVE` lại; chỉ tạm đặt `stop-writes-on-bgsave-error no` nếu chấp nhận chạy không có bản lưu.
- **Phòng ngừa:** cảnh báo dung lượng đĩa và `rdb_last_bgsave_status`; đĩa riêng cho dữ liệu Redis.

### 5.4 Master không persistence tự khởi động lại, xoá sạch replica

- **Triệu chứng:** sau khi master crash và được container runtime khởi động lại trong vài giây, cả master lẫn replica đều trống.
- **Nguyên nhân:** master tắt persistence nên lên lại rỗng; replica đồng bộ theo master rỗng (mục 3.6). Sentinel chưa kịp failover vì master quay lại quá nhanh.
- **Phát hiện:** log replica có `Full resync` ngay sau khi master khởi động; `INFO keyspace` trống trên mọi node.
- **Khắc phục:** khôi phục từ bản sao lưu RDB.
- **Phòng ngừa:** bật persistence trên master, hoặc tắt tự khởi động lại của master để Sentinel failover trước.

### 5.5 AOF bị hỏng sau mất điện

- **Triệu chứng:** Redis không khởi động, log báo AOF có lỗi định dạng.
- **Nguyên nhân:** máy mất điện khi đang ghi; phần cuối file dở dang (thường được `aof-load-truncated` xử lý), hoặc lỗi ở giữa do đĩa.
- **Phát hiện:** log khởi động; `redis-check-aof` chỉ ra vị trí lỗi.
- **Khắc phục:** sao lưu file gốc, chạy `redis-check-aof --fix` (cắt từ chỗ lỗi, mất các lệnh sau đó), khởi động; nếu mất quá nhiều, khôi phục từ RDB sao lưu.
- **Phòng ngừa:** giữ `aof-load-truncated yes`, sao lưu RDB định kỳ, đĩa có bảo vệ ghi.

### 5.6 `appendfsync always` trên đĩa mạng

- **Triệu chứng:** sau khi bật `always` "cho an toàn", độ trễ lệnh ghi tăng từ dưới 1 ms lên vài ms, thông lượng ghi giảm mạnh.
- **Nguyên nhân:** mỗi vòng event loop có ghi phải chờ fsync; đĩa mạng của cloud có độ trễ fsync tính bằng mili giây.
- **Phát hiện:** `LATENCY LATEST` có `aof-fsync-always`; độ trễ ghi phía client tăng.
- **Khắc phục:** chuyển về `everysec`.
- **Phòng ngừa:** dữ liệu không được mất một giao dịch nào thì đặt ở database; Redis dùng `everysec` cộng replication.

## 6. Trade-off, so sánh và khi nào không dùng

| Tiêu chí | RDB | AOF `everysec` | RDB + AOF |
|---|---|---|---|
| Mất dữ liệu tối đa | Từ lần snapshot cuối | Khoảng 1–2 giây | Khoảng 1–2 giây |
| Kích thước file | Nhỏ | Lớn hơn, cần rewrite | Cả hai |
| Thời gian khởi động | Nhanh | Nhanh nếu có RDB preamble | Nạp AOF |
| Chi phí khi chạy | Fork định kỳ | Ghi đĩa liên tục, fork khi rewrite | Cả hai |
| Sao lưu | Rất tiện (một file) | Kém tiện hơn | Dùng RDB |

Cây quyết định: cache thuần → tắt persistence (kiểm chứng database chịu được cache trống). Dữ liệu tạm có thể mất vài phút → RDB. Dữ liệu người dùng thấy (session, giỏ hàng) → AOF `everysec` cộng replica và sao lưu RDB. Dữ liệu không được mất → database, không phải Redis.

## 7. Góc phỏng vấn

:::interview "RDB và AOF khác nhau thế nào? Chọn cấu hình persistence ra sao?"
RDB chụp toàn bộ dataset tại một thời điểm bằng fork và copy-on-write: file nhỏ, khởi động nhanh, tiện sao lưu, nhưng mất mọi thay đổi sau lần chụp cuối. AOF ghi nối từng lệnh ghi, fsync theo `always`/`everysec`/`no`; `everysec` mất khoảng 1–2 giây khi mất điện, cần rewrite định kỳ (multi-part AOF từ 7.0, base dạng RDB). Chọn theo dữ liệu: cache tắt hẳn, dữ liệu người dùng dùng AOF `everysec` cộng RDB để sao lưu, dữ liệu không được mất để ở database. Điểm cộng: tách instance theo mức chịu mất.
:::

:::interview "Fork khi `BGSAVE` hoặc AOF rewrite gây sự cố gì? Cấu hình gì để giảm?"
Fork dừng luồng chính trong lúc sao chép page table, tỉ lệ với lượng RAM, gây đợt trễ định kỳ. Copy-on-write làm RAM tăng theo số trang bị sửa trong lúc lưu, có thể gấp đôi, dẫn tới swap hoặc OOM killer. Giảm bằng: `vm.overcommit_memory=1`, tắt Transparent Huge Pages, chừa RAM ngoài `maxmemory`, giữ instance vừa phải (chia shard), chạy persistence trên replica, theo dõi `latest_fork_usec` và sự kiện `fork` trong latency monitor.
:::

## Key takeaways

- RDB chụp nhanh bằng fork và copy-on-write; AOF ghi từng lệnh, `everysec` mất khoảng 1–2 giây khi mất điện.
- Fork làm luồng chính dừng và RAM có thể tăng gần gấp đôi; đặt `vm.overcommit_memory=1`, tắt THP, chừa RAM.
- Tách instance theo mức chịu mất dữ liệu: cache không persistence, giỏ hàng AOF và `noeviction`.
- Master tắt persistence mà tự khởi động lại có thể xoá sạch replica.
- Theo dõi `rdb_last_bgsave_status`, `aof_last_write_status`, `latest_fork_usec`; sao lưu từ replica và thử khôi phục định kỳ.
