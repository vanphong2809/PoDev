---
id: art-redis-hot-key-big-key
slug: redis-hot-key-big-key
title: "Hot key và big key trong Redis: phát hiện, xử lý và thiết kế để tránh"
summary: "Vì sao key nóng làm một shard quá tải và key lớn làm Redis đứng hình; phát hiện bằng --hotkeys, --bigkeys và metric; xử lý bằng cache cục bộ, nhân bản, chia key, UNLINK; case study flash sale."
topic: redis
subtopic: "Sự cố"
level: expert
readTimeMin: 33
tags: [redis, hot-key, big-key, cluster, local-cache, sharding, unlink, flash-sale]
updatedAt: 2026-11-14
relatedQuestions: [q-redis-06, q-redis-32]
relatedArticles: [redis-cluster-hash-slots, redis-memory-eviction, redis-performance-internals, redis-caching-patterns, system-design-flash-sale, redis-production-incidents]
---

Thêm shard giúp Redis chịu tải lớn hơn, với điều kiện tải được chia đều. Hot key và big key là hai cách tải không chia được: một key nhận hàng chục nghìn request mỗi giây luôn nằm trên một shard, một key nặng hàng trăm MB luôn được xử lý trọn trên một luồng. Cluster mười shard vẫn sập nếu một shard sập. Bài này giải thích vì sao hai loại key này nguy hiểm, cách tìm chúng trước khi chúng gây sự cố, cách xử lý khi sự cố đang xảy ra, và cách thiết kế để chúng không xuất hiện.

## 1. Tổng quan: hot key và big key là gì và tại sao cần quan tâm

Mục này mô tả hai sự cố của ShopNow và giới thiệu các nhóm giải pháp.

### 1.1 Vấn đề cần giải quyết

20 giờ tối, flash sale bán iPhone giá sốc. Cluster `redis-cache` có 6 master, CPU trung bình 25%. Trong 30 giây đầu, một master lên 100% CPU, độ trễ của nó tăng từ dưới 1 ms lên vài trăm ms, mọi request đọc các key khác nằm trên master đó cũng chậm theo: giỏ hàng, session, giá của hàng nghìn sản phẩm không liên quan. Năm master còn lại vẫn rảnh. Nguyên nhân: trang sản phẩm flash sale được 60.000 người mở mỗi giây, mỗi lần đọc key `catalog:product:777` (18 KB) và `stock:{sku-777}`, cả hai nằm trên cùng một master.

Một sự cố khác, lặng lẽ hơn: lúc 0 giờ, job dọn dữ liệu chạy `DEL campaign:summer:participants`, một set 9 triệu phần tử tích luỹ cả mùa hè. Redis đứng 4 giây. Sentinel suýt failover.

### 1.2 Hot key và big key là gì

**Hot key** là key nhận lượng truy cập lớn bất thường so với các key khác, tới mức một shard (một luồng xử lý, một card mạng) không phục vụ nổi. Ngưỡng không cố định: phụ thuộc kích thước value và phần cứng; một key 20 KB với 50.000 lượt đọc mỗi giây đã là khoảng 1 GB/s băng thông mạng.

**Big key** là key có value lớn (string nhiều MB) hoặc cấu trúc nhiều phần tử (hash, set, sorted set, list hàng trăm nghìn tới hàng triệu phần tử), khiến thao tác trên nó (đọc toàn bộ, xoá, di chuyển, hết hạn) tốn nhiều thời gian trên luồng chính hoặc nhiều băng thông.

Phép so sánh: Redis Cluster như **một dãy quầy thu ngân**, mỗi quầy một nhân viên, khách được xếp vào quầy theo chữ cái đầu của tên. Hot key là khi một nghìn khách cùng tên "An" xếp hàng ở quầy A trong khi quầy khác vắng. Big key là một khách đẩy tới quầy một xe hàng hai nghìn món: không ai sau người đó được tính tiền cho tới khi xong.

### 1.3 Dùng để làm gì

Hiểu hot key và big key giúp bạn:

- Thiết kế key cho tính năng có lưu lượng tập trung (flash sale, trang chủ, sự kiện trực tiếp) trước khi ra mắt.
- Phát hiện sớm cấu trúc đang lớn dần (danh sách người tham gia, log hoạt động) trước khi chúng làm Redis đứng.
- Xử lý nhanh khi một shard quá tải mà các shard khác rảnh.
- Lên kế hoạch resharding, failover, sao lưu không bị chặn bởi một key.

### 1.4 Các nhóm giải pháp (và khi nào không cần)

| Vấn đề | Nhóm giải pháp | Đánh đổi |
|---|---|---|
| Hot key đọc | Cache cục bộ trong JVM, đọc từ replica, nhân bản key | Dữ liệu lệch vài giây; bộ nhớ ứng dụng |
| Hot key ghi | Chia key thành nhiều key con (sharded counter), gộp ghi | Đọc phải cộng nhiều key; mất nguyên tử toàn cục |
| Big key | Chia nhỏ theo bucket, phân trang, giới hạn kích thước | Code phức tạp hơn |
| Xoá big key | `UNLINK`, lazyfree, xoá dần | Bộ nhớ giải phóng chậm hơn |
| Lưu lượng đột biến | Rate limit, hàng chờ ảo, tính trước | Một phần người dùng phải chờ |

Khi nào không cần làm gì: key được truy cập nhiều nhưng shard vẫn dư địa lớn (đo, đừng đoán); cấu trúc lớn nhưng chỉ được thao tác bằng lệnh O(1) và không bao giờ bị xoá nguyên khối hay di chuyển.

### 1.5 Bài viết này đi qua những gì

- Vì sao hot key và big key gây sự cố, với số liệu ước lượng.
- Phát hiện: công cụ của Redis, metric phía server và phía client.
- Xử lý hot key đọc và ghi; xử lý và xoá big key.
- Code cho từng kỹ thuật trong Spring Boot.
- Sáu sự cố, vận hành production, và case study flash sale đầy đủ.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Hot key | Key nhận lưu lượng vượt khả năng một shard | `catalog:product:777` lúc flash sale |
| Big key | Key có value hoặc số phần tử rất lớn | Set 9 triệu phần tử |
| Hot slot / hot shard | Slot hoặc shard chịu phần lớn tải | Một master 100% CPU |
| Cache cục bộ (L1) | Bản sao trong bộ nhớ JVM trước Redis | Caffeine TTL 2 giây |
| Nhân bản key | Ghi cùng value vào N key khác slot, đọc ngẫu nhiên một bản | `product:777#0..7` |
| Sharded counter | Chia một bộ đếm thành N key con | `views:777:0..15` |
| Bucket | Chia một cấu trúc lớn thành nhiều key nhỏ theo hàm băm | `participants:{c}:17` |
| `--hotkeys` | Tuỳ chọn `redis-cli` tìm key có tần suất LFU cao | Cần policy LFU |
| `--bigkeys`, `--memkeys` | Tìm key lớn nhất theo số phần tử / theo bộ nhớ | Chạy trên replica |
| Lazyfree | Giải phóng bộ nhớ ở luồng nền | `UNLINK`, `lazyfree-lazy-expire` |

Mô hình tư duy: **tải của một shard là tổng tải của các key trên nó**; Cluster chia được key, không chia được một key. Mọi giải pháp hot key đều biến **một key thành nhiều key** (nhiều bản, nhiều phần) hoặc **chặn request trước khi tới Redis** (cache cục bộ, rate limit). Mọi giải pháp big key đều biến **một thao tác lớn thành nhiều thao tác nhỏ**.

## 3. Cơ chế hoạt động

Mục này giải thích vì sao từng loại key gây hại, cách phát hiện, và cơ chế của từng giải pháp.

### 3.1 Vì sao hot key làm sập một shard

Ba giới hạn của một shard bị chạm cùng lúc:

1. **CPU một luồng:** mỗi lệnh `GET` tốn vài micro giây thực thi, cộng chi phí đọc ghi socket. Một luồng xử lý được hữu hạn lệnh mỗi giây (thường cỡ 100.000–200.000 lệnh đơn giản không pipeline, tuỳ phần cứng). 60.000 lượt mở trang, mỗi lượt 3–4 lệnh tới cùng shard, là 200.000 lệnh mỗi giây.
2. **Băng thông mạng:** value 18 KB × 60.000 lượt mỗi giây ≈ 1,08 GB/s, tức khoảng 8,6 Gbps, vượt card mạng 5 hoặc 10 Gbps của nhiều loại máy ảo. Khi mạng bão hoà, mọi phản hồi của shard chậm lại, kể cả key nhỏ.
3. **Output buffer:** phản hồi chờ gửi dồn trong output buffer của từng client, đẩy bộ nhớ lên và có thể kích hoạt eviction (bài 3.3).

Cluster không giúp được: key `catalog:product:777` thuộc đúng một slot, một master. Replica chỉ giúp nếu client được cấu hình đọc từ replica, và chỉ chia tải cho số replica của shard đó (thường 1–2).

Sơ đồ dưới cho thấy một shard bão hoà trong khi shard khác rảnh, và cache cục bộ thay đổi bức tranh thế nào:

```flow
title: Hot key: một shard bão hoà, cache cục bộ chặn phần lớn request trước Redis
actors: 20 instance ứng dụng, Shard 3 (giữ key nóng), Shard 1 và 2, Cache cục bộ L1
20 instance ứng dụng -> Shard 3 (giữ key nóng): 60.000 GET catalog:product:777 mỗi giây | Mỗi value 18 KB.
Shard 3 (giữ key nóng) -> Shard 3 (giữ key nóng): CPU 100%, mạng khoảng 8,6 Gbps | Mọi key khác trên shard này cũng chậm.
20 instance ứng dụng -> Shard 1 và 2: request bình thường | CPU 20%: không giúp được shard 3.
20 instance ứng dụng -x Shard 3 (giữ key nóng): timeout giỏ hàng, session nằm cùng shard | Sự cố lan sang tính năng không liên quan.
note: Bật cache cục bộ TTL 2 giây cho key nóng
20 instance ứng dụng -> Cache cục bộ L1: đọc product:777 | Phần lớn request trả từ bộ nhớ JVM.
Cache cục bộ L1 -> Shard 3 (giữ key nóng): mỗi instance tối đa 1 lần mỗi 2 giây | 20 instance: khoảng 10 request mỗi giây.
Shard 3 (giữ key nóng) --> Cache cục bộ L1: value | Shard trở về mức tải bình thường.
```

**Hệ quả thực tế:** hot key là vấn đề của thiết kế truy cập, không phải dung lượng; thêm shard hay máy lớn hơn chỉ đẩy ngưỡng ra xa một chút.

### 3.2 Vì sao big key gây sự cố

Big key gây hại ở nhiều thời điểm khác nhau trong vòng đời của nó:

1. **Đọc toàn bộ:** `HGETALL`, `SMEMBERS`, `LRANGE 0 -1`, `GET` một chuỗi 50 MB: O(N) trên luồng chính, cộng băng thông và output buffer (bài 2.1).
2. **Xoá:** `DEL` giải phóng từng phần tử trên luồng chính; 9 triệu phần tử có thể tốn vài giây. Xoá **ngầm** cũng vậy: key hết hạn (TTL) hoặc bị eviction cũng bị giải phóng trên luồng chính nếu không bật `lazyfree-lazy-expire`, `lazyfree-lazy-eviction`; đây là nguồn của các đợt trễ "ngẫu nhiên" không có lệnh nào trong `SLOWLOG` từ ứng dụng.
3. **Di chuyển:** resharding dùng `MIGRATE` từng key, chặn cả node nguồn và đích trong lúc chuyển; key 500 MB có thể vượt timeout (bài 3.2).
4. **Replication:** mỗi lệnh sửa một phần tử chỉ gửi lệnh đó, nhưng full resync và `RESTORE` gửi cả key; big key làm full sync lâu hơn.
5. **Bộ nhớ và cân bằng:** một key 5 GB làm shard của nó lệch hẳn so với các shard khác, không cân bằng lại được bằng resharding.
6. **Encoding:** cấu trúc vượt ngưỡng listpack chuyển sang dạng đầy đủ, tốn bộ nhớ hơn nhiều lần (bài 3.3).

Sơ đồ dưới so sánh xoá big key bằng `DEL` và `UNLINK`:

```flow
title: Xoá set 9 triệu phần tử: DEL chặn mọi client, UNLINK trả về ngay
actors: Job dọn dẹp, Redis (luồng chính), Luồng nền lazyfree, Service đăng nhập
Job dọn dẹp -> Redis (luồng chính): DEL campaign:summer:participants
Redis (luồng chính) -> Redis (luồng chính): giải phóng 9 triệu phần tử | Khoảng 4 giây (số liệu minh hoạ).
Service đăng nhập -x Redis (luồng chính): GET session ... timeout | Chờ sau lệnh DEL.
Redis (luồng chính) --> Job dọn dẹp: (integer) 1
note: Cách đúng
Job dọn dẹp -> Redis (luồng chính): UNLINK campaign:summer:participants
Redis (luồng chính) -> Luồng nền lazyfree: gỡ key khỏi keyspace, giao việc giải phóng | O(1) trên luồng chính.
Redis (luồng chính) --> Job dọn dẹp: (integer) 1 | Trả về ngay.
Service đăng nhập -> Redis (luồng chính): GET session ... | Không bị ảnh hưởng.
Luồng nền lazyfree -> Luồng nền lazyfree: giải phóng 9 triệu phần tử | Bộ nhớ giảm dần trong vài giây.
```

**Hệ quả thực tế:** big key là món nợ trả dần: mỗi thao tác toàn khối, mỗi lần hết hạn, mỗi lần resharding đều trả một phần. Phát hiện và chia nhỏ sớm rẻ hơn nhiều so với xử lý khi nó đã lên hàng GB.

### 3.3 Phát hiện hot key

Không có một công cụ hoàn hảo; ShopNow kết hợp bốn nguồn:

1. **Lệch tải giữa các shard:** `instantaneous_ops_per_sec`, CPU luồng chính, `instantaneous_output_kbps` theo từng master (qua `--cluster call`, hoặc exporter). Một master gấp nhiều lần các master khác là dấu hiệu đầu tiên và rẻ nhất.
2. **`redis-cli --hotkeys`:** dùng `SCAN` duyệt key và `OBJECT FREQ` để lấy bộ đếm LFU; **chỉ chạy được khi `maxmemory-policy` là `allkeys-lfu` hoặc `volatile-lfu`** (bộ đếm tần suất chỉ được duy trì khi đó). Kết quả là ước lượng tần suất gần đây, không phải số request chính xác.
3. **Metric phía client:** ứng dụng đếm số lần truy cập theo key (lấy mẫu 1%, gom theo tiền tố hoặc theo key cụ thể trong top-K) và đẩy lên Micrometer. Đây là nguồn chính xác nhất về "ai đang đọc gì", và hoạt động cả khi policy không phải LFU.
4. **`MONITOR` trong vài giây** trên replica khi đang điều tra: thấy mọi lệnh, nhưng tốn tài nguyên lớn (bài 2.1); chỉ dùng lấy mẫu ngắn, không bao giờ trên master đang quá tải.

**Hệ quả thực tế:** đặt cảnh báo lệch tải giữa shard và metric top-K key phía client trước sự kiện lớn; `--hotkeys` là công cụ điều tra, không phải giám sát liên tục.

### 3.4 Phát hiện big key

1. **`redis-cli --bigkeys`:** dùng `SCAN` duyệt toàn bộ key, với mỗi kiểu báo key có nhiều phần tử nhất (string thì theo độ dài). Nhanh, nhưng "nhiều phần tử" không đồng nghĩa "tốn bộ nhớ" (hash 100.000 field ngắn có thể nhỏ hơn một string 50 MB).
2. **`redis-cli --memkeys`:** dùng `MEMORY USAGE` cho từng key, báo key tốn bộ nhớ nhất theo kiểu. Chậm hơn `--bigkeys`.
3. **`MEMORY USAGE key SAMPLES 0`:** đo chính xác một key (`SAMPLES 0` duyệt mọi phần tử, tốn thời gian với key lớn); mặc định lấy mẫu 5 phần tử.
4. **Phân tích file RDB offline:** chép RDB từ bản sao lưu, dùng công cụ phân tích RDB để liệt kê mọi key với kích thước; không tạo tải gì cho Redis đang chạy, phù hợp với dataset lớn.

Cả ba cách đầu đều quét keyspace bằng `SCAN`, nên chạy trên **replica**, ngoài giờ cao điểm, với `-i 0.01` (nghỉ giữa các lần `SCAN`) để giảm tải.

**Hệ quả thực tế:** chạy quét big key định kỳ (hằng tuần) và đưa kết quả thành metric "phần tử lớn nhất theo tiền tố"; cảnh báo khi vượt ngưỡng (ví dụ 100.000 phần tử hoặc 10 MB).

### 3.5 Xử lý hot key đọc

| Kỹ thuật | Cơ chế | Giảm tải cho shard | Đánh đổi |
|---|---|---|---|
| Cache cục bộ (L1) | Mỗi instance giữ bản trong JVM, TTL ngắn | Từ N request xuống khoảng (số instance / TTL) | Lệch tối đa một TTL; cần xoá khi đổi |
| Đọc từ replica | `ReadFrom.REPLICA_PREFERRED` | Chia cho 1 + số replica | Chỉ chia vài lần; dữ liệu lệch vài ms |
| Nhân bản key | Ghi N bản `key#0..N-1` ở các slot khác nhau, đọc bản ngẫu nhiên | Chia cho N shard | Ghi N lần; các bản có thể lệch nhau trong chốc lát |
| Giảm kích thước value | Tách phần nóng (giá, tồn kho) khỏi phần ít đổi (mô tả, ảnh) | Giảm băng thông | Thêm key, thêm lệnh |
| Tính trước, phục vụ tĩnh | Đẩy trang sản phẩm flash sale lên CDN | Gần như toàn bộ | Chỉ hợp với dữ liệu ít đổi |

Cache cục bộ là kỹ thuật hiệu quả nhất cho key đọc nhiều mà chấp nhận lệch vài giây; thường kết hợp với logical expire (bài 2.2) để không có stampede khi bản cục bộ hết hạn ở cùng lúc trên 20 instance.

Nhân bản key hợp khi dữ liệu phải lệch ít hơn TTL cục bộ chấp nhận được, hoặc số instance ứng dụng rất lớn (mỗi instance làm mới bản cục bộ cũng là tải). Hash tag phải đảm bảo các bản nằm ở **slot khác nhau**: `product:777#0` và `product:777#1` không có hash tag nên được băm khác nhau; kiểm tra bằng `CLUSTER KEYSLOT`.

**Hệ quả thực tế:** bắt đầu bằng cache cục bộ cho các key nóng biết trước; giữ nhân bản key cho trường hợp đặc biệt.

### 3.6 Xử lý hot key ghi

Hot key ghi khó hơn vì các bản sao không giúp: mọi lệnh ghi phải tới master sở hữu key.

- **Sharded counter:** bộ đếm lượt xem `views:777` thành 16 key `views:777:0..15` (không hash tag, rải nhiều slot); mỗi lần ghi chọn ngẫu nhiên một key con để `INCR`; đọc bằng `MGET` 16 key và cộng. Mất tính nguyên tử toàn cục (đọc có thể thấy tổng của các thời điểm hơi khác nhau), chấp nhận được với số liệu thống kê.
- **Gộp ghi trong ứng dụng:** mỗi instance cộng dồn trong bộ nhớ (`LongAdder`) và đẩy lên Redis mỗi giây bằng `INCRBY`; 20 instance tạo 20 lệnh mỗi giây thay vì hàng chục nghìn. Mất tối đa một giây số liệu khi instance chết.
- **Chia tài nguyên có giới hạn:** cổng tồn kho flash sale không thể đếm xấp xỉ: không được bán vượt. Chia 1.000 suất thành 10 key con `stock:{sku-777:0}..{sku-777:9}`, mỗi key 100 suất ở slot khác nhau; request chọn ngẫu nhiên một key con, script trừ trên key đó, hết thì thử key con khác. Tổng số suất bán ra vẫn không vượt 1.000 vì mỗi key con tự bảo đảm không âm. Đổi lại, gần cuối chương trình, request phải thử nhiều key con mới tìm thấy suất còn lại.

**Hệ quả thực tế:** hot key ghi cần quyết định rõ mức chính xác nghiệp vụ yêu cầu: thống kê thì gộp và chia thoải mái; tài nguyên có hạn thì chia thành nhiều phần, mỗi phần tự bảo đảm bất biến.

### 3.7 Xử lý big key

1. **Chia theo bucket:** set người tham gia chiến dịch thành `participants:{c42}:<0..255>` theo băm user id; thêm, kiểm tra, xoá một người chỉ chạm một bucket. Đếm tổng bằng `SCARD` 256 bucket (hoặc giữ bộ đếm riêng). Với Cluster, bỏ hash tag chung để bucket rải đều; giữ hash tag chung nếu cần thao tác nhiều bucket nguyên tử (thường không cần).
2. **Phân trang thay vì đọc toàn bộ:** `HSCAN`, `SSCAN`, `ZRANGE ... LIMIT`.
3. **Giới hạn ở tầng ghi:** `LTRIM` sau `LPUSH`, `ZREMRANGEBYRANK` giữ top N, `XADD ... MAXLEN ~`.
4. **Không lưu blob lớn:** JSON 5 MB của "toàn bộ danh mục" chia thành từng sản phẩm; file lớn để ở object storage, Redis giữ đường dẫn.
5. **Xoá an toàn:** `UNLINK` thay `DEL`; bật `lazyfree-lazy-expire`, `lazyfree-lazy-eviction`, `lazyfree-lazy-server-del`, `lazyfree-lazy-user-del`; hoặc xoá dần từng lô bằng `HSCAN` + `HDEL` khi muốn kiểm soát tải tuyệt đối.

**Hệ quả thực tế:** mọi cấu trúc có thể tăng không giới hạn theo thời gian hoặc theo số người dùng phải có giới hạn hoặc chia bucket ngay từ thiết kế ban đầu.

## 4. Sử dụng trong thực tế

Mục này hiện thực phát hiện và xử lý cho ShopNow.

### 4.1 Quét big key định kỳ trên replica

Job chạy mỗi tuần lúc 3 giờ sáng trên từng replica của cluster, lưu kết quả và đẩy metric:

```bash
#!/usr/bin/env bash
set -euo pipefail
for node in $(redis-cli -h redis-cache-0 CLUSTER NODES | awk '$3 ~ /slave/ {split($2,a,"@"); print a[1]}'); do
  host=${node%:*}; port=${node#*:}
  redis-cli -h "$host" -p "$port" --memkeys -i 0.01 > "/reports/memkeys-$host-$(date +%F).txt"
  redis-cli -h "$host" -p "$port" --bigkeys -i 0.01 > "/reports/bigkeys-$host-$(date +%F).txt"
done
# Trích dòng "Biggest ... found" và đẩy lên hệ thống metric (rút gọn)
grep -h 'Biggest' /reports/*-"$(date +%F)".txt
```

`-i 0.01` nghỉ 10 ms sau mỗi 100 lệnh `SCAN`, kéo dài thời gian quét nhưng giữ tải thấp. Quét trên replica vì dữ liệu giống master. Báo cáo được so với tuần trước: key nào lớn gấp đôi trong một tuần là ứng viên cần chia bucket trước khi thành sự cố.

### 4.2 Đếm truy cập theo key phía client

Để biết key nóng mà không phụ thuộc policy LFU, ShopNow bọc lớp đọc cache, lấy mẫu 1% và đếm top-K bằng một sketch nhỏ trong bộ nhớ, xuất ra Micrometer mỗi phút:

```java
@Component
public class HotKeyTracker {
    private static final Logger log = LoggerFactory.getLogger(HotKeyTracker.class);
    private final ConcurrentHashMap<String, LongAdder> counts = new ConcurrentHashMap<>();

    public void record(String key) {
        if (ThreadLocalRandom.current().nextInt(100) != 0) return;          // lấy mẫu 1%
        if (counts.size() > 10_000 && !counts.containsKey(key)) return;     // giới hạn bộ nhớ
        counts.computeIfAbsent(key, k -> new LongAdder()).increment();
    }

    @Scheduled(fixedRate = 60_000)
    public void publishTop() {
        Map<String, LongAdder> snapshot = Map.copyOf(counts);
        counts.clear();
        snapshot.entrySet().stream()
            .sorted((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()))
            .limit(20)
            .forEach(e -> log.info("hotkey key={} estimated_per_min={}",
                e.getKey(), e.getValue().sum() * 100));                          // nhân lại tỉ lệ mẫu
    }
}
```

Kết quả được ghi ra log có cấu trúc thay vì metric, vì tag `key` có độ đa dạng rất cao sẽ làm phình hệ thống metric; công cụ log (Loki, Elasticsearch) gộp và vẽ top key theo thời gian. Gộp từ 20 instance cho bức tranh toàn hệ thống: key nào có hàng nghìn lượt mỗi giây trên mỗi instance là ứng viên cache cục bộ. Trên môi trường điều tra, bổ sung bằng `redis-cli --hotkeys` nếu cluster dùng LFU.

### 4.3 Cache cục bộ cho key nóng biết trước

Sản phẩm flash sale được biết trước 24 giờ. ShopNow đánh dấu chúng trong danh sách `catalog:hot-products` và dùng Caffeine với làm mới không chặn:

```java
@Component
public class HotProductCache {
    private final LoadingCache<Long, ProductView> local;
    private final StringRedisTemplate redis;
    private volatile Set<Long> hotIds = Set.of();

    public HotProductCache(ProductQueryService remote, StringRedisTemplate redis) {
        this.redis = redis;
        this.local = Caffeine.newBuilder()
            .maximumSize(500)
            .refreshAfterWrite(Duration.ofSeconds(2))     // sau 2 giây: lần đọc kế tiếp kích hoạt nạp lại ở nền
            .expireAfterWrite(Duration.ofSeconds(30))     // Redis lỗi lâu: tối đa 30 giây dữ liệu cũ
            .build(remote::getProduct);                   // nạp từ Redis (rồi database nếu miss)
    }

    public ProductView get(long id, Function<Long, ProductView> fallback) {
        return hotIds.contains(id) ? local.get(id) : fallback.apply(id);
    }

    @Scheduled(fixedDelay = 10_000)
    void refreshHotIds() {
        Set<String> ids = redis.opsForSet().members("catalog:hot-products");   // tập nhỏ: SMEMBERS an toàn
        if (ids != null) hotIds = ids.stream().map(Long::valueOf).collect(Collectors.toUnmodifiableSet());
    }
}
```

`refreshAfterWrite` khác `expireAfterWrite`: sau 2 giây, request vẫn nhận ngay bản hiện có, Caffeine nạp lại ở nền (một lần mỗi key mỗi instance), nên không có stampede cục bộ. Với 20 instance, tải lên Redis cho mỗi sản phẩm nóng chỉ khoảng 10 request mỗi giây, bất kể 60.000 lượt xem. Giá hiển thị có thể lệch tối đa vài giây; giá dùng để tính tiền khi đặt hàng đọc từ database.

### 4.4 Nhân bản key đọc

Khi số instance ứng dụng rất lớn (hàng trăm pod) hoặc dữ liệu phải lệch ít hơn, ShopNow nhân bản key tình trạng tồn kho hiển thị ra 8 bản ở 8 slot:

```java
private static final int REPLICAS = 8;

public void publishStockDisplay(String sku, String status) {      // gọi khi tồn kho đổi trạng thái
    redis.executePipelined((RedisCallback<Object>) conn -> {
        for (int i = 0; i < REPLICAS; i++) {
            conn.stringCommands().set(("stockview:" + sku + "#" + i).getBytes(StandardCharsets.UTF_8),
                status.getBytes(StandardCharsets.UTF_8), Expiration.seconds(300), SetOption.upsert());
        }
        return null;
    });
}

public String stockDisplay(String sku) {
    int i = ThreadLocalRandom.current().nextInt(REPLICAS);
    return redis.opsForValue().get("stockview:" + sku + "#" + i);
}
```

Trước khi dùng, kiểm tra 8 key rơi vào các slot của các master khác nhau (`CLUSTER KEYSLOT`, so với bảng slot); với 6 master, 8 bản thường phủ phần lớn master nhưng không bảo đảm, có thể chọn hậu tố sao cho mỗi bản ở một master khác. Ghi 8 bản trong một pipeline (không nguyên tử): trong vài mili giây các bản có thể lệch nhau, chấp nhận được với trạng thái "còn hàng / sắp hết".

### 4.5 Sharded counter và gộp ghi trong ứng dụng

Bộ đếm lượt xem sản phẩm flash sale nhận 60.000 lần tăng mỗi giây. Hai lớp: gộp trong JVM, rồi chia key con:

```java
private final ConcurrentHashMap<Long, LongAdder> pending = new ConcurrentHashMap<>();

public void recordView(long productId) {
    pending.computeIfAbsent(productId, id -> new LongAdder()).increment();   // không gọi Redis
}

@Scheduled(fixedRate = 1_000)
public void flush() {
    pending.forEach((id, adder) -> {
        long n = adder.sumThenReset();
        if (n == 0) return;
        int shard = ThreadLocalRandom.current().nextInt(16);
        redis.opsForValue().increment("views:" + id + ":" + shard, n);    // 16 key con, rải nhiều slot
    });
}

public long totalViews(long productId) {
    List<String> keys = IntStream.range(0, 16).mapToObj(s -> "views:" + productId + ":" + s).toList();
    return redis.opsForValue().multiGet(keys).stream()
        .filter(Objects::nonNull).mapToLong(Long::parseLong).sum();
}
```

Gộp trong JVM giảm từ 60.000 xuống 20 lệnh mỗi giây (một mỗi instance), nên chia 16 key con gần như không còn cần thiết cho tải; nó vẫn hữu ích khi số instance lên hàng trăm. Mất tối đa 1 giây số liệu của instance bị kill: ghi trong tài liệu và gọi `flush()` khi shutdown (`@PreDestroy`).

### 4.6 Chia big key theo bucket và xoá an toàn

Set người tham gia chiến dịch được thiết kế lại thành 256 bucket:

```java
private static int bucketOf(long userId) { return (int) Math.floorMod(Long.hashCode(userId) * 0x9E3779B9L, 256); }

public boolean join(String campaign, long userId) {
    String key = "participants:" + campaign + ":" + bucketOf(userId);
    Long added = redis.opsForSet().add(key, Long.toString(userId));       // SADD, O(1)
    redis.expire(key, Duration.ofDays(120));
    return added != null && added == 1;
}

public long count(String campaign) {
    return IntStream.range(0, 256).parallel()
        .mapToLong(b -> Optional.ofNullable(redis.opsForSet().size("participants:" + campaign + ":" + b)).orElse(0L))
        .sum();
}
```

Với 9 triệu người, mỗi bucket khoảng 35.000 phần tử: vẫn là set đầy đủ (không listpack), nhưng xoá, di chuyển, `SSCAN` từng bucket đều nhanh. Đếm tổng 256 lệnh `SCARD` (O(1) mỗi lệnh) có thể thay bằng một bộ đếm riêng tăng khi `added == 1`. Xoá chiến dịch: `UNLINK` từng bucket, không có lệnh nào chặn lâu. Với big key cũ còn tồn tại, xoá dần:

```bash
# Xoá dần set lớn trên phiên bản không thể dùng UNLINK, hoặc khi muốn giới hạn tải tuyệt đối
cursor=0
while :; do
  read -r cursor members < <(redis-cli --no-raw SSCAN campaign:summer:participants "$cursor" COUNT 1000 | tr '\n' ' ')
  [ -n "$members" ] && redis-cli SREM campaign:summer:participants $members > /dev/null
  [ "$cursor" = "0" ] && break
  sleep 0.01
done
```

Script minh hoạ (rút gọn, chưa xử lý phần tử có ký tự đặc biệt); trên Redis 4.0 trở lên, `UNLINK` là đủ cho hầu hết trường hợp.

### 4.7 Chuẩn bị flash sale

Checklist ShopNow chạy 24 giờ trước mỗi flash sale:

1. Đưa id sản phẩm vào `catalog:hot-products`; xác nhận cache cục bộ nhận danh sách (metric số key trong L1).
2. Nạp sẵn key sản phẩm và key hiển thị tồn kho; logical expire cho key cache (bài 2.2).
3. Chia cổng tồn kho thành key con (mục 3.6), kiểm tra slot của từng key con nằm ở master khác nhau.
4. Rate limit và hàng chờ ảo ở gateway cho trang sản phẩm flash sale (`system-design-flash-sale`).
5. Load test trên staging với tỉ lệ request thật: 70% vào 5 sản phẩm; theo dõi CPU từng master, băng thông mạng từng node.
6. Dashboard riêng cho sự kiện: ops/s, CPU, mạng theo từng master; top key phía client; tỉ lệ hit L1.
7. Kế hoạch dự phòng: cờ tính năng tắt hiển thị số lượng tồn chính xác (đổi sang "còn hàng / hết hàng"), nút tăng TTL cache cục bộ lên 10 giây.

### 4.8 Cổng tồn kho chia thành key con

Cổng tồn kho là hot key ghi không được xấp xỉ. ShopNow chia 1.000 suất thành 10 key con, mỗi key một hash tag riêng để rơi vào slot khác nhau; script giữ chỗ của bài 2.3 được giữ nguyên, chỉ chạy trên một key con mỗi lần.

```java
private static final int PARTS = 10;

public void prepare(String sku, int totalStock) {                      // chạy trước giờ mở bán
    int base = totalStock / PARTS, extra = totalStock % PARTS;
    for (int i = 0; i < PARTS; i++) {
        String tag = "{" + sku + ":" + i + "}";
        redis.opsForValue().set("stock:" + tag, Integer.toString(base + (i < extra ? 1 : 0)));
        redis.delete("holds:" + tag);
    }
}

public ReserveResult reserve(String sku, long userId) {
    if (Boolean.TRUE.equals(redis.hasKey("soldout:" + sku))) return ReserveResult.SOLD_OUT;   // chặn sớm
    int start = ThreadLocalRandom.current().nextInt(PARTS);
    for (int k = 0; k < PARTS; k++) {
        String tag = "{" + sku + ":" + ((start + k) % PARTS) + "}";
        Long r = redis.execute(RESERVE, List.of("stock:" + tag, "holds:" + tag), Long.toString(userId), "1");
        if (r >= 0) return ReserveResult.reserved(r);
        if (r == -2) return ReserveResult.ALREADY_RESERVED;           // đã giữ ở key con này
    }
    redis.opsForValue().set("soldout:" + sku, "1", Duration.ofMinutes(30));
    return ReserveResult.SOLD_OUT;
}
```

Ba điểm cần biết khi chia. Thứ nhất, kiểm tra "mỗi người một suất" giờ chỉ đúng **trong một key con**: một người có thể giữ ở key con 3 rồi ở key con 7. ShopNow chặn bằng một key riêng `bought:{sku}:{userId}` ghi bằng `SET NX` trước khi gọi script, hoặc chấp nhận và kiểm tra lại khi tạo đơn trong database (nơi có ràng buộc duy nhất). Thứ hai, khi tổng tồn còn ít, phần lớn key con đã về 0 và request phải thử nhiều lần; khoá `soldout:{sku}` (cache trạng thái hết hàng, sự cố 5.3 ở bài flash sale) chặn sớm mọi request sau khi đã hết. Thứ ba, tổng số suất giữ chỗ vẫn bảo đảm không vượt 1.000 vì mỗi key con tự bảo đảm không âm; đó là bất biến duy nhất cần giữ, và nó được giữ cục bộ.

Kiểm chứng bằng test đồng thời như bài 2.3 với 50.000 người dùng ảo: tổng suất giữ chỗ đúng bằng 1.000, mỗi key con về 0, phân bố lệnh giữa các master đều (đo bằng `INFO commandstats` trên từng master trong lúc chạy), và không người dùng nào giữ được hai suất dù gửi request từ nhiều thiết bị cùng lúc.

## 5. Bẫy thường gặp và sự cố

### 5.1 Một shard 100% CPU lúc flash sale

- **Triệu chứng:** độ trễ tăng vọt cho một phần request không liên quan; một master CPU 100%, các master khác dưới 30%.
- **Nguyên nhân:** hot key đọc (trang sản phẩm) và ghi (cổng tồn kho) trên cùng một master.
- **Phát hiện:** lệch `instantaneous_ops_per_sec` giữa master; top key phía client; `--hotkeys` trên replica nếu dùng LFU.
- **Khắc phục:** bật cache cục bộ cho key nóng (cờ tính năng sẵn sàng), đọc từ replica, rate limit trang sản phẩm.
- **Phòng ngừa:** checklist mục 4.7; tách key nóng ghi và đọc khỏi nhau; load test với phân bố tải thật.

### 5.2 Mạng của một node bão hoà vì value lớn

- **Triệu chứng:** CPU master chỉ 60%, nhưng độ trễ tăng; `instantaneous_output_kbps` của node sát giới hạn mạng.
- **Nguyên nhân:** key trang chủ 200 KB (toàn bộ banner, danh sách sản phẩm nổi bật) đọc 5.000 lần mỗi giây, khoảng 1 GB/s.
- **Phát hiện:** metric mạng theo node; `MEMORY USAGE` của key nóng.
- **Khắc phục:** cache cục bộ; tách key thành nhiều phần nhỏ chỉ đọc phần cần.
- **Phòng ngừa:** giới hạn kích thước value cache (ví dụ 20 KB) kèm cảnh báo; nén value lớn.

### 5.3 `DEL` big key làm Redis đứng 4 giây

- **Triệu chứng:** đợt timeout toàn hệ thống lúc 0 giờ; Sentinel ghi `+sdown`.
- **Nguyên nhân:** job dọn dẹp xoá set 9 triệu phần tử bằng `DEL`.
- **Phát hiện:** `SLOWLOG` có `DEL` hàng triệu micro giây; `LATENCY LATEST` sự kiện `command`.
- **Khắc phục:** chuyển sang `UNLINK`.
- **Phòng ngừa:** bật lazyfree; chia bucket; cảnh báo big key hằng tuần.

### 5.4 Big key hết hạn gây đợt trễ "ngẫu nhiên"

- **Triệu chứng:** đợt trễ 1–2 giây vài lần mỗi tuần, không trùng với job nào, `SLOWLOG` không có lệnh ứng dụng nào chậm.
- **Nguyên nhân:** cấu trúc lớn có TTL hết hạn và bị giải phóng trên luồng chính trong chu kỳ expire.
- **Phát hiện:** `LATENCY LATEST` có sự kiện `expire-del` hoặc `expire-cycle`; `expired_keys` tăng cùng lúc.
- **Khắc phục:** `CONFIG SET lazyfree-lazy-expire yes`.
- **Phòng ngừa:** bật lazyfree cho expire và eviction trong cấu hình chuẩn; tránh big key.

### 5.5 Resharding thất bại giữa chừng

- **Triệu chứng:** `rebalance` dừng với lỗi timeout; cluster có slot ở trạng thái `MIGRATING`.
- **Nguyên nhân:** `MIGRATE` một sorted set 1,2 GB vượt timeout, chặn cả hai node.
- **Phát hiện:** log `redis-cli --cluster`; `CLUSTER NODES` thấy slot đang migrating.
- **Khắc phục:** `redis-cli --cluster fix`; chia nhỏ key rồi thử lại.
- **Phòng ngừa:** quét big key trước mọi lần resharding (bài 3.2).

### 5.6 Một shard đầy bộ nhớ trong khi các shard khác còn trống

- **Triệu chứng:** một master báo OOM hoặc evict liên tục, các master khác dùng 40% bộ nhớ.
- **Nguyên nhân:** vài big key (hoặc hash tag quá rộng) dồn trên một shard; resharding theo số slot không cân bằng được.
- **Phát hiện:** `used_memory` theo master; `--memkeys` trên shard đó.
- **Khắc phục:** chia big key; di chuyển slot chứa key lớn sang master trống hơn như biện pháp tạm.
- **Phòng ngừa:** cảnh báo chênh lệch bộ nhớ giữa shard; quy ước hash tag theo thực thể nhỏ.

## 6. Trade-off, so sánh và khi nào không dùng

| Kỹ thuật | Hiệu quả | Chi phí | Không dùng khi |
|---|---|---|---|
| Cache cục bộ | Rất cao với key đọc | Lệch dữ liệu, bộ nhớ JVM | Dữ liệu phải chính xác tới từng lần đọc |
| Đọc từ replica | Thấp (chia vài lần) | Lệch vài ms | Cần read-your-writes |
| Nhân bản key | Cao, theo số bản | Ghi nhiều lần, các bản lệch nhau | Dữ liệu ghi nhiều |
| Sharded counter, gộp ghi | Rất cao với ghi | Đọc phải cộng, mất nguyên tử toàn cục | Bộ đếm cần chính xác tuyệt đối từng thời điểm |
| Chia tài nguyên có hạn | Cao | Phức tạp khi gần hết | Lưu lượng thấp |
| Chia bucket big key | Cao | Code phức tạp, thao tác toàn cục chậm hơn | Cấu trúc luôn nhỏ |

## 7. Vận hành production

**Giám sát liên tục:**

| Metric | Cảnh báo khi |
|---|---|
| Chênh lệch ops/s giữa các master | Master lớn nhất > 3 lần trung vị trong 5 phút |
| CPU luồng chính từng master | > 80% |
| Băng thông mạng ra từng node | > 70% giới hạn loại máy |
| Chênh lệch `used_memory` giữa master | > 50% |
| Phần tử lớn nhất theo tiền tố (quét tuần) | > 100.000 phần tử hoặc > 10 MB |
| Sự kiện latency `expire-del`, `eviction-del` | Bất kỳ, kéo dài > 100 ms |

**Case study: flash sale tháng 11 (tình huống minh hoạ dựng từ các sự cố điển hình).**

*Bối cảnh:* cluster 6 master, mỗi master 1 replica, 24 instance ứng dụng. Flash sale 5 sản phẩm, dự kiến 40.000 lượt xem mỗi giây.

*Dòng thời gian:*

- 19:59: CPU trung bình các master 22%.
- 20:00:05: master 4 lên 92% CPU, `instantaneous_output_kbps` gần 9 Gbps. Độ trễ p99 của API giỏ hàng tăng từ 15 ms lên 900 ms.
- 20:00:40: cảnh báo "chênh lệch ops/s giữa master" kích hoạt. Kỹ sư trực mở dashboard top key phía client: `catalog:product:777` (21 KB) và `stock:{sku-777}` chiếm 85% lệnh tới master 4.
- 20:02: bật cờ tính năng cache cục bộ cho 5 sản phẩm flash sale (đã có sẵn code nhưng chưa bật, vì danh sách sản phẩm nóng được nạp nhầm môi trường).
- 20:02:30: lượt đọc tới master 4 giảm 90%; CPU về 35%. Cổng tồn kho vẫn là hot key ghi nhưng chỉ khoảng 3.000 lệnh mỗi giây, master chịu được.
- 20:15: chương trình kết thúc, không bán vượt.

*Tác động:* khoảng 2 phút độ trễ cao cho mọi tính năng có key trên master 4 (giỏ hàng, một phần session); tỉ lệ lỗi thanh toán 4% trong 2 phút.

*Nguyên nhân gốc:* (1) danh sách sản phẩm nóng nạp vào staging thay vì production, cache cục bộ không hoạt động; (2) value trang sản phẩm 21 KB vì chứa toàn bộ mô tả và 30 ảnh, trong khi trang flash sale chỉ cần tên, giá, ảnh chính; (3) giỏ hàng và cache sản phẩm chung một cluster, hot key của cache làm chậm giỏ hàng.

*Hành động:* kiểm tra tự động danh sách sản phẩm nóng trên production 1 giờ trước sự kiện (metric số key trong L1 phải bằng số sản phẩm); tách key `catalog:product:<id>:summary` 2 KB cho trang flash sale; tách giỏ hàng sang cluster riêng (bài 2.4 mục 4.1); thêm vào load test kịch bản 70% lưu lượng vào 5 sản phẩm.

## 8. Góc phỏng vấn

:::interview "Hot key và big key trong Redis: phát hiện và xử lý thế nào?"
Hot key là key có lưu lượng vượt khả năng một shard (một luồng, một card mạng); Cluster không chia được một key. Phát hiện bằng lệch ops/s, CPU, mạng giữa các master, metric top key phía client, `redis-cli --hotkeys` (cần policy LFU). Xử lý đọc bằng cache cục bộ TTL ngắn có làm mới nền, đọc từ replica, nhân bản key ra nhiều slot; xử lý ghi bằng gộp ghi trong ứng dụng, sharded counter, chia tài nguyên thành nhiều key con. Big key là key có value hoặc số phần tử rất lớn; phát hiện bằng `--bigkeys`, `--memkeys`, `MEMORY USAGE`, phân tích RDB offline trên replica; xử lý bằng chia bucket, phân trang, giới hạn kích thước khi ghi, xoá bằng `UNLINK` và bật lazyfree cho expire và eviction.
:::

:::interview "Flash sale làm một shard Redis 100% CPU vì hot key: xử lý tức thời và thiết kế lại thế nào?"
Tức thời: xác định key (top key phía client, lệch tải theo master), bật cache cục bộ cho key đọc nóng, chuyển đọc sang replica, rate limit hoặc hàng chờ ảo ở gateway, giảm dữ liệu trả về (tắt hiển thị tồn kho chính xác). Thiết kế lại: danh sách sản phẩm nóng nạp trước với cache cục bộ và logical expire, value tóm tắt nhỏ cho trang flash sale, cổng tồn kho chia thành nhiều key con ở các slot khác nhau, tách dữ liệu nhạy cảm (giỏ hàng, session) khỏi cluster cache, load test với phân bố tải lệch thật, cảnh báo chênh lệch giữa các shard.
:::

## Key takeaways

- Cluster chia được key, không chia được một key: hot key và big key luôn dồn tải lên một shard, một luồng.
- Phát hiện hot key bằng lệch tải giữa shard và top key phía client; `--hotkeys` cần policy LFU.
- Hot key đọc: cache cục bộ có làm mới nền, replica, nhân bản key; hot key ghi: gộp ghi, chia key con.
- Big key: chia bucket, phân trang, giới hạn khi ghi; xoá bằng `UNLINK`, bật lazyfree cho expire và eviction.
- Trước sự kiện lớn: nạp sẵn, value nhỏ, tách dữ liệu nhạy cảm khỏi cluster cache, load test với tải lệch thật.
