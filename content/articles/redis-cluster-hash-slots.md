---
id: art-redis-cluster-hash-slots
slug: redis-cluster-hash-slots
title: "Redis Cluster: hash slot, MOVED/ASK, resharding và failover theo shard"
summary: "Redis Cluster chia dữ liệu bằng 16.384 hash slot: client định tuyến, MOVED và ASK, resharding, failover theo shard, hash tag và giới hạn nhiều key, làm mới topology trong Lettuce, chuyển từ Redis đơn."
topic: redis
subtopic: "Cluster"
level: advanced
readTimeMin: 29
tags: [redis, cluster, hash-slot, sharding, moved, ask, hash-tag, lettuce]
updatedAt: 2026-11-13
relatedQuestions: [q-redis-04, q-redis-26, q-redis-27]
relatedArticles: [redis-replication-sentinel, redis-atomicity-lua, redis-hot-key-big-key, system-design-consistent-hashing, redis-distributed-lock]
---

Khi dữ liệu không còn vừa RAM một máy, hoặc một luồng xử lý lệnh của Redis đã chạy hết công suất, Sentinel không giúp được vì vẫn chỉ có một master nhận ghi. Redis Cluster chia dữ liệu ra nhiều master theo hash slot và tự failover cho từng phần. Đổi lại, nó thay đổi cách ứng dụng làm việc với key: lệnh nhiều key, Lua, transaction đều bị giới hạn, và client phải theo kịp topology. Bài này giải thích Cluster từ hash slot tới failover, cách cấu hình Spring Boot, và những sự cố hay gặp khi chuyển từ Redis đơn sang Cluster.

## 1. Tổng quan: Redis Cluster là gì và tại sao cần

Mục này trình bày giới hạn mà ShopNow chạm tới và các cách vượt qua nó.

### 1.1 Vấn đề cần giải quyết

`redis-cache` của ShopNow tăng lên 70 GB khi mở thêm ngành hàng, trong khi loại máy ảo lớn nhất đội được duyệt có 64 GB RAM. Cùng lúc, giờ cao điểm Redis xử lý khoảng 180.000 lệnh mỗi giây và luồng chính chạy 95% CPU (số liệu minh hoạ); thêm replica chỉ giúp đọc, còn ghi vẫn dồn vào một master. Mua máy lớn hơn chỉ đẩy giới hạn ra xa thêm vài tháng, và một instance 100 GB có thời gian fork, thời gian nạp lại, thời gian full resync đều tăng theo (bài 2.4, 3.1).

### 1.2 Redis Cluster là gì

**Redis Cluster** là chế độ chạy nhiều Redis cùng nhau như một kho dữ liệu, trong đó không gian key được chia thành **16.384 hash slot**, mỗi slot do đúng một **master** phụ trách. Mỗi master có thể có replica; khi master chết, các master còn lại bầu một replica của nó lên thay. Không có thành phần trung tâm: các node trao đổi trạng thái với nhau qua **cluster bus**, và client được thông báo khi nó hỏi nhầm node.

Phép so sánh: một **kho hàng lớn chia thành 16.384 ô kệ**, mỗi ô có số. Sản phẩm nào để ô nào được tính bằng công thức từ mã sản phẩm. Mỗi nhân viên trông một dãy ô; nhân viên giỏi nhớ bảng "ô nào ai trông" để đi thẳng tới đúng người. Khi chuyển ô từ người này sang người kia, người cũ chỉ đường cho khách tới người mới.

```text
                    16.384 slot
   0 ............ 5460 | 5461 ......... 10922 | 10923 ......... 16383
   +-------------------+----------------------+----------------------+
   |   Master A        |   Master B           |   Master C           |
   |   replica A1      |   replica B1         |   replica C1         |
   +-------------------+----------------------+----------------------+
          ^                      ^                      ^
          +-------- client giữ bảng slot -> node, gửi thẳng ---------+
```

### 1.3 Dùng để làm gì

- Dataset lớn hơn RAM một máy: chia ra nhiều master.
- Tải ghi hoặc CPU vượt một luồng: mỗi master xử lý một phần lệnh.
- Failover tự động theo từng shard, không cần Sentinel.
- Thêm bớt node khi tải thay đổi, di chuyển slot không cần dừng hệ thống.

### 1.4 Vì sao chọn Redis Cluster (và khi nào không)

| Cách chia dữ liệu | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Chia ở client (hash key mod N) | Đơn giản | Đổi N là xáo trộn gần hết key; không failover | Cache tạm, ít thay đổi |
| Proxy (twemproxy, Envoy) | Client không đổi | Thêm một tầng mạng; failover tuỳ proxy | Không đổi được client |
| Redis Cluster | Chính thức, failover, resharding trực tuyến | Giới hạn nhiều key, client phải hỗ trợ Cluster | Dataset/tải vượt một máy |
| Managed cluster mode | Không tự vận hành | Ràng buộc nhà cung cấp, chi phí | Đội không muốn vận hành |

Khi nào **không** nên dùng Cluster: dataset và tải vừa một máy (Sentinel đơn giản hơn); ứng dụng phụ thuộc nhiều vào thao tác nhiều key tuỳ ý, Lua đụng nhiều key không liên quan, hoặc nhiều database số (`SELECT 1`); hoặc vấn đề thật là một key quá nóng (Cluster không chia nhỏ được một key, bài 4.1).

### 1.5 Bài viết này đi qua những gì

- Hash slot, hash tag, và vì sao 16.384.
- Client định tuyến, `MOVED`, `ASK`, resharding.
- Gossip, phát hiện lỗi, failover theo shard, khi nào cả cluster ngừng phục vụ.
- Giới hạn của lệnh nhiều key, Lua, transaction, Pub/Sub, `SCAN`.
- Thực hành: tạo cluster, Spring Boot, thiết kế key, resharding, chuyển từ Redis đơn.
- Vận hành production và sáu sự cố.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Hash slot | Một trong 16.384 ô; key thuộc slot `CRC16(key) mod 16384` | `CLUSTER KEYSLOT cart:user:42` |
| Hash tag | Phần trong `{}` đầu tiên của key, chỉ phần đó được băm | `stock:{sku-7}`, `holds:{sku-7}` cùng slot |
| Cluster bus | Kết nối giữa các node (cổng dữ liệu + 10000) để gossip, failover | 16379 |
| `MOVED` | Slot thuộc node khác vĩnh viễn; client cập nhật bảng slot | `-MOVED 5474 10.0.1.12:6379` |
| `ASK` | Slot đang di chuyển; chỉ chuyển hướng lần này | `-ASK 5474 10.0.1.13:6379` |
| `ASKING` | Lệnh client gửi trước lệnh gốc khi theo `ASK` | Cho node đích nhận lệnh cho slot đang nhập |
| Resharding | Di chuyển slot giữa các master | `redis-cli --cluster reshard` |
| PFAIL / FAIL | Một node nghi ngờ / đa số master xác nhận node đã chết | Kích hoạt failover |
| `cluster-node-timeout` | Thời gian không phản hồi trước khi bị nghi ngờ | Mặc định 15.000 ms |
| `CROSSSLOT` | Lỗi khi một lệnh đụng key ở nhiều slot | `MGET a b` khác slot |

Mô hình tư duy: **slot là đơn vị của mọi thứ trong Cluster**: đơn vị phân phối, đơn vị di chuyển, đơn vị nguyên tử của thao tác nhiều key, đơn vị failover (theo master sở hữu nó). Một key không bao giờ bị chia; một slot không bao giờ thuộc hai master cùng lúc trong trạng thái ổn định.

## 3. Cơ chế hoạt động

Mục này đi theo đường của một lệnh, rồi tới các thay đổi topology: di chuyển slot và failover.

### 3.1 Từ key tới slot tới node

1. Client lấy key, nếu key chứa `{...}` có nội dung khác rỗng thì chỉ lấy phần trong cặp ngoặc đầu tiên.
2. Tính `CRC16` của phần đó, lấy dư cho 16.384: được số slot.
3. Tra bảng slot → node (client đã tải bằng `CLUSTER SHARDS` từ Redis 7.0, hoặc `CLUSTER SLOTS` ở bản cũ hơn), gửi lệnh tới master sở hữu slot.

Slot là lớp trung gian giữa key và node. Thêm một master chỉ cần chuyển một số slot sang nó; key trong các slot khác không đổi chỗ. Khác với `hash(key) mod N`, nơi đổi N làm gần như mọi key đổi vị trí (bài `system-design-consistent-hashing` so sánh các cách).

:::tip Vì sao 16.384 slot?
Mỗi node gửi bitmap các slot nó sở hữu trong mỗi gói heartbeat. 16.384 slot là 2 KB; 65.536 slot sẽ là 8 KB mỗi gói, tốn băng thông khi cluster lớn. Thiết kế giả định cluster không quá khoảng 1.000 master, nên 16.384 slot vẫn đủ mịn để chia đều.
:::

**Hệ quả thực tế:** vị trí của key được quyết định bởi tên key. Thiết kế tên key (hash tag) chính là thiết kế cách dữ liệu được chia.

### 3.2 Client định tuyến và `MOVED`

Client "thông minh" (Lettuce, Jedis, Redisson ở chế độ cluster) giữ bảng slot trong bộ nhớ và gửi thẳng tới đúng node. Khi bảng cũ (sau resharding hay failover), node nhận nhầm trả:

```text
GET cart:user:42
-MOVED 5474 10.0.1.12:6379
```

Client gửi lại lệnh tới `10.0.1.12:6379` và cập nhật bảng (một số client cập nhật đúng slot đó, số khác tải lại toàn bộ bảng). Số lần chuyển hướng tối đa cho một lệnh được giới hạn (`spring.data.redis.cluster.max-redirects`) để tránh vòng lặp khi topology đang hỗn loạn. Client không hỗ trợ cluster (như `redis-cli` không có `-c`) chỉ báo lỗi `MOVED`.

**Hệ quả thực tế:** `MOVED` thỉnh thoảng là bình thường sau thay đổi topology; `MOVED` liên tục nghĩa là client không cập nhật bảng slot, mỗi lệnh tốn hai round trip.

### 3.3 Resharding: `MIGRATING`, `IMPORTING` và `ASK`

Di chuyển slot 5474 từ master A sang master D diễn ra trực tuyến:

1. D được đánh dấu `IMPORTING 5474`, A được đánh dấu `MIGRATING 5474`.
2. Công cụ (`redis-cli --cluster reshard`) lặp: `CLUSTER GETKEYSINSLOT 5474 100` trên A, rồi `MIGRATE` từng lô key sang D. `MIGRATE` là nguyên tử với mỗi key: key được ghi vào D rồi xoá khỏi A, cả hai node bị chặn trong lúc chuyển một key.
3. Trong lúc đó, lệnh cho slot 5474 tới A: key còn ở A thì A trả lời; key đã sang D thì A trả `ASK 5474 D`.
4. Client theo `ASK` gửi `ASKING` rồi lệnh gốc tới D, **không** cập nhật bảng slot (phần lớn slot vẫn ở A).
5. Khi hết key, `CLUSTER SETSLOT 5474 NODE D` trên các node; từ đây A trả `MOVED` cho slot 5474.

Sơ đồ dưới đi qua một lệnh trong lúc slot đang di chuyển và sau khi xong:

```flow
title: Đọc key trong lúc slot di chuyển: ASK cho lần này, MOVED khi đã xong
actors: Client (Lettuce), Master A (MIGRATING), Master D (IMPORTING)
Client (Lettuce) -> Master A (MIGRATING): GET cart:user:42 | Bảng slot nói 5474 thuộc A.
Master A (MIGRATING) --> Client (Lettuce): -ASK 5474 D | Key đã được MIGRATE sang D.
Client (Lettuce) -> Master D (IMPORTING): ASKING rồi GET cart:user:42 | Không cập nhật bảng slot.
Master D (IMPORTING) --> Client (Lettuce): giá trị
Client (Lettuce) -> Master A (MIGRATING): GET cart:user:7 | Key này chưa chuyển: A trả lời luôn.
Master A (MIGRATING) --> Client (Lettuce): giá trị
note: Công cụ chuyển hết key và chạy CLUSTER SETSLOT 5474 NODE D
Client (Lettuce) -> Master A (MIGRATING): GET cart:user:42
Master A (MIGRATING) --> Client (Lettuce): -MOVED 5474 D | Lúc này mới cập nhật bảng slot.
```

Ràng buộc trong lúc di chuyển: lệnh nhiều key mà một phần key đã sang D, một phần còn ở A, nhận lỗi `TRYAGAIN`; client thử lại sau. Key lớn (hash hàng triệu field) làm `MIGRATE` chặn cả hai node lâu, có thể vượt timeout.

**Hệ quả thực tế:** resharding an toàn với dữ liệu bình thường nhưng nên chạy giờ thấp điểm, và phải xử lý big key trước (bài 4.1).

### 3.4 Gossip, phát hiện lỗi và failover theo shard

Mỗi node gửi `PING`/`PONG` tới một số node khác trên cluster bus, mang theo trạng thái của chính nó và thông tin về vài node khác (gossip). Khi master B chết:

1. Node nào không nhận được trả lời của B trong `cluster-node-timeout` (mặc định 15.000 ms) đánh dấu B là **PFAIL** và loan tin qua gossip.
2. Khi đa số master báo PFAIL về B trong một khoảng thời gian, một master đánh dấu B là **FAIL** và phát thông báo cho toàn cluster.
3. Replica của B (B1) bắt đầu ứng cử sau một độ trễ ngắn (replica có offset lớn hơn ứng cử sớm hơn), tăng **epoch** và xin phiếu các master.
4. Đa số master đồng ý thì B1 thành master, nhận các slot của B, phát cấu hình mới với epoch mới hơn; các node cập nhật theo epoch cao nhất.
5. Client gửi lệnh tới B (đã chết) bị timeout, hoặc tới node khác nhận `MOVED` về B1; client làm mới topology.

Sơ đồ dưới cho thấy failover và vai trò của việc làm mới topology phía client:

```flow
title: Master B chết: replica B1 được bầu, client làm mới bảng slot
actors: Client (Lettuce), Master B, Replica B1, Master A và C
Client (Lettuce) -> Master B: HGET cart:user:42 ... | Slot 5474 thuộc B.
Master B -x Client (Lettuce): không trả lời, timeout 500 ms | B đã chết.
Master A và C -> Master A và C: quá 15 giây không có PONG: PFAIL, đa số đồng ý: FAIL
Replica B1 -> Master A và C: xin phiếu với epoch mới | Replica có offset lớn nhất ứng cử trước.
Master A và C --> Replica B1: đồng ý (đa số master) | B1 thành master của các slot 5461–10922.
Client (Lettuce) -> Master A và C: CLUSTER SHARDS (adaptive refresh do timeout lặp lại) | Không bật làm mới: client giữ bảng cũ.
Master A và C --> Client (Lettuce): slot 5461–10922 thuộc B1
Client (Lettuce) -> Replica B1: HGET cart:user:42 ... | Thành công.
note: Gián đoạn với slot của B ≈ cluster-node-timeout + bầu chọn + client làm mới topology
```

**Hệ quả thực tế:** `cluster-node-timeout` quyết định thời gian gián đoạn tối thiểu; client không làm mới topology đúng lúc có thể kéo dài gián đoạn hơn nhiều so với failover thật (sự cố 5.2).

### 3.5 Khi nào cả cluster ngừng phục vụ

- **Mất một shard hoàn toàn** (master và mọi replica của nó): với `cluster-require-full-coverage yes` (mặc định), toàn bộ cluster ngừng nhận lệnh vì có slot không ai phục vụ. Đặt `no` để các slot còn lại vẫn hoạt động; `cluster-allow-reads-when-down` (6.0+) cho phép đọc khi cluster ở trạng thái lỗi.
- **Master ở phía thiểu số khi mạng chia:** sau `cluster-node-timeout`, master không liên lạc được với đa số master tự ngừng nhận ghi; trước thời điểm đó nó vẫn nhận ghi, và các ghi đó có thể mất khi replica phía đa số được nâng (giống split brain ở bài 3.1).
- **Không đủ đa số master** để bầu: failover không xảy ra.
- **Replica migration:** nếu một master mất hết replica, cluster có thể chuyển một replica thừa từ master khác sang (`cluster-allow-replica-migration yes`, giữ lại ít nhất `cluster-migration-barrier` replica ở master cũ), giảm nguy cơ mất hẳn một shard.

**Hệ quả thực tế:** tối thiểu 3 master, mỗi master ít nhất một replica, master và replica của cùng shard nằm ở hai vùng khác nhau; với cache, cân nhắc `cluster-require-full-coverage no` để mất một shard chỉ làm mất một phần cache.

### 3.6 Những gì bị giới hạn

| Thao tác | Trong Cluster |
|---|---|
| `MGET`, `MSET`, `DEL k1 k2`, `SUNION`, `SINTERSTORE`, `RENAME` | Chỉ khi mọi key cùng slot, nếu không `CROSSSLOT` |
| `MULTI`/`EXEC`, `WATCH` | Mọi key cùng slot, cùng node |
| Lua `EVAL`, Functions | Mọi key truyền qua `KEYS` và cùng slot |
| `SELECT n` | Chỉ có database 0 |
| `KEYS`, `SCAN`, `DBSIZE`, `FLUSHALL` | Chạy trên từng node; phải lặp qua mọi master |
| Pub/Sub thường | Phát tới mọi node; dùng sharded Pub/Sub (7.0+) cho lưu lượng lớn |
| Một key rất lớn hoặc rất nóng | Không chia được; nằm trọn trong một shard |

Một số client che bớt giới hạn: Lettuce tự tách `MGET`/`MSET`/`DEL` nhiều key theo slot, gửi song song và ghép kết quả. Nhưng khi đó thao tác **không còn nguyên tử**: `MSET` có thể thành công một nửa.

**Hệ quả thực tế:** thao tác cần nguyên tử trên nhiều key phải được thiết kế để các key cùng slot ngay từ tên key.

### 3.7 Hash tag: công cụ và cái bẫy

Hash tag cho phép gom các key liên quan vào một slot: `stock:{sku-7}`, `holds:{sku-7}` cùng slot nên script giữ chỗ (bài 2.3) chạy được. Quy tắc chính xác: lấy `{` đầu tiên và `}` đầu tiên sau nó; nếu giữa chúng không có ký tự nào (`{}`), cả key được băm.

Cái bẫy là gom **quá nhiều**: dùng `{tenant-42}` cho mọi key của một khách hàng doanh nghiệp lớn đặt toàn bộ dữ liệu và tải của họ vào một slot, một master. Slot không chia nhỏ được, nên master đó quá tải trong khi các master khác rảnh.

**Hệ quả thực tế:** hash tag theo thực thể nhỏ cần nguyên tử (một sản phẩm, một đơn hàng, một người dùng), không theo nhóm lớn (một tenant, một ngày).

## 4. Sử dụng trong thực tế

Mục này dựng `redis-cache` của ShopNow thành cluster 3 master, 3 replica, cấu hình Spring Boot và chuyển dữ liệu từ Redis đơn.

### 4.1 Tạo cluster

Mỗi node chạy với cấu hình cluster:

```text
# redis.conf trên cả 6 node
port 6379
cluster-enabled yes
cluster-config-file nodes.conf      # Redis tự ghi, không sửa tay
cluster-node-timeout 5000           # gián đoạn ngắn hơn mặc định 15 giây; mạng nội bộ ổn định
cluster-require-full-coverage no    # cache: mất một shard không làm dừng cả cluster
requirepass ${REDIS_PASSWORD}
masterauth ${REDIS_PASSWORD}
maxmemory 20gb
maxmemory-policy allkeys-lru
```

Tạo cluster và kiểm tra:

```bash
redis-cli -a "$REDIS_PASSWORD" --cluster create \
  10.0.1.11:6379 10.0.2.11:6379 10.0.3.11:6379 \
  10.0.1.12:6379 10.0.2.12:6379 10.0.3.12:6379 \
  --cluster-replicas 1

redis-cli -a "$REDIS_PASSWORD" --cluster check 10.0.1.11:6379
redis-cli -a "$REDIS_PASSWORD" -h 10.0.1.11 CLUSTER INFO | grep -E 'cluster_state|cluster_slots_ok|cluster_known_nodes'
```

`--cluster-replicas 1` cho mỗi master một replica; công cụ cố đặt replica khác máy với master của nó, nhưng không biết về vùng sẵn sàng, nên kiểm tra lại bằng `CLUSTER NODES` và dùng `CLUSTER REPLICATE <node-id>` để sửa nếu master và replica cùng vùng. Kết quả mong đợi: `cluster_state:ok`, `cluster_slots_ok:16384`.

### 4.2 Spring Boot ở chế độ cluster

```yaml
spring:
  data:
    redis:
      password: ${REDIS_PASSWORD}
      timeout: 500ms
      connect-timeout: 1s
      cluster:
        nodes: 10.0.1.11:6379,10.0.2.11:6379,10.0.3.11:6379
        max-redirects: 3
      lettuce:
        cluster:
          refresh:
            adaptive: true      # làm mới khi gặp MOVED, ASK, mất kết nối lặp lại
            period: 30s         # và làm mới định kỳ
```

`nodes` chỉ cần vài node làm điểm khởi đầu; Lettuce tải toàn bộ topology từ chúng. `adaptive: true` là thiết lập quan trọng nhất: thiếu nó, sau failover Lettuce có thể tiếp tục gửi tới node đã chết tới lần làm mới định kỳ (hoặc mãi mãi nếu không có định kỳ). Kiểm chứng: diễn tập failover (`CLUSTER FAILOVER` trên một replica) trong lúc chạy tải, đo thời gian lỗi phía ứng dụng.

Hai chi tiết nữa khi đưa lên production. Thứ nhất, danh sách `nodes` nên dùng tên DNS hoặc nhiều địa chỉ ở nhiều vùng: nếu mọi node khởi đầu cùng chết khi ứng dụng khởi động, nó không tải được topology. Thứ hai, khi cluster chạy sau NAT hoặc trong Kubernetes, địa chỉ mà node quảng bá trong `CLUSTER SHARDS` phải là địa chỉ ứng dụng kết nối được (`cluster-announce-ip`, `cluster-announce-hostname` từ 7.0); nếu không, Lettuce tải được topology nhưng không kết nối được tới node nào trong đó, triệu chứng là timeout ngay sau khi khởi động dù `nodes` đúng. Bật log `DEBUG` cho `io.lettuce.core.cluster` trên staging để thấy các lần làm mới topology và địa chỉ mà client thực sự dùng.

### 4.3 Thiết kế key với hash tag

ShopNow quy ước hash tag theo thực thể nhỏ nhất cần thao tác nguyên tử:

```text
cart:user:{42}                 giỏ hàng của user 42
checkout:{42}:c-9f1            ảnh chụp giỏ khi đặt hàng, cùng slot với giỏ hàng
stock:{sku-7}  holds:{sku-7}   cổng tồn kho flash sale, dùng chung trong một script
catalog:product:1001           cache sản phẩm: không cần hash tag, phân tán đều
```

Vì sao `cart:user:{42}` thay vì `cart:{user}:42`: ngoặc chứa phần thay đổi (id) thì các user rải đều khắp slot; ngoặc chứa phần cố định (`{user}`) sẽ dồn mọi giỏ hàng vào một slot. Kiểm chứng bằng `CLUSTER KEYSLOT`:

```bash
redis-cli CLUSTER KEYSLOT 'stock:{sku-7}'     # (integer) 1873
redis-cli CLUSTER KEYSLOT 'holds:{sku-7}'     # (integer) 1873
redis-cli CLUSTER KEYSLOT 'cart:{user}:42'    # cùng một slot cho mọi user: sai
```

Thêm một test đơn vị kiểm tra các nhóm key dùng chung trong script có cùng slot, dùng `SlotHash.getSlot(key)` của Lettuce, để lỗi `CROSSSLOT` bị bắt trong CI thay vì trên production.

### 4.4 Thao tác nhiều key trong Spring

Với `RedisTemplate` trên cluster:

- `multiGet` qua nhiều slot vẫn chạy: Spring và Lettuce tách theo slot, gửi song song, ghép kết quả đúng thứ tự. Không nguyên tử, nhưng với đọc cache điều đó không quan trọng.
- `executePipelined` hoạt động; các lệnh được gom theo node.
- `SessionCallback` với `MULTI`/`EXEC` trên cluster không được hỗ trợ cho key ở nhiều slot; dùng Lua với hash tag.
- `redis.execute(script, keys, args)` yêu cầu mọi key trong `keys` cùng slot.

```java
// Đọc 48 sản phẩm ở nhiều slot: hợp lệ trên cluster, Lettuce tách theo slot
List<ProductView> views = productTemplate.opsForValue().multiGet(keys);

// Script giữ chỗ: hai key phải cùng slot nhờ hash tag
redis.execute(RESERVE, List.of("stock:{sku-7}", "holds:{sku-7}"), "42", "1");
```

### 4.5 Thêm node và resharding

Giờ cao điểm cuối năm, ShopNow thêm master thứ tư:

```bash
# Thêm node trống làm master, rồi thêm replica cho nó
redis-cli --cluster add-node 10.0.1.13:6379 10.0.1.11:6379
redis-cli --cluster add-node 10.0.2.13:6379 10.0.1.11:6379 --cluster-slave --cluster-master-id <id-node-mới>

# Chia lại slot đều cho 4 master; master mới đang có 0 slot
redis-cli --cluster rebalance 10.0.1.11:6379 --cluster-use-empty-masters --cluster-pipeline 100

# Theo dõi trong lúc chạy
watch -n 5 "redis-cli --cluster info 10.0.1.11:6379"
```

`rebalance` di chuyển khoảng 4.096 slot sang node mới, theo lô `--cluster-pipeline 100` key mỗi lần `MIGRATE`. Trước khi chạy: tìm big key (`--bigkeys` trên từng master), vì một key 500 MB làm `MIGRATE` chặn và timeout. Trong lúc chạy: theo dõi độ trễ ứng dụng và số lỗi `TRYAGAIN`, `ASK`. Nếu lệnh bị gián đoạn, `redis-cli --cluster fix` đưa các slot đang ở trạng thái `MIGRATING`/`IMPORTING` về trạng thái nhất quán.

### 4.6 Lệnh quản trị trên mọi node

`SCAN`, `INFO`, `SLOWLOG` chỉ thấy dữ liệu của node nhận lệnh. Chạy trên mọi master bằng `--cluster call`:

```bash
redis-cli -a "$REDIS_PASSWORD" --cluster call 10.0.1.11:6379 INFO memory | grep used_memory_human
redis-cli -a "$REDIS_PASSWORD" --cluster call 10.0.1.11:6379 SLOWLOG GET 5
redis-cli -a "$REDIS_PASSWORD" --cluster call 10.0.1.11:6379 DBSIZE
```

So sánh `used_memory` và `instantaneous_ops_per_sec` giữa các master là cách nhanh nhất phát hiện phân bố lệch (một master gấp đôi các master khác là dấu hiệu hot slot hoặc big key). Với `SCAN` toàn cluster trong code, Lettuce có `ScanIterator` hỗ trợ duyệt lần lượt các node; trong công cụ vận hành, chạy `redis-cli --scan` trên từng master.

### 4.7 Chuyển từ Redis đơn sang Cluster

Checklist ShopNow dùng khi chuyển `redis-cache`:

1. **Tìm lệnh nhiều key và script:** grep code tìm `multiGet`, `execute(script`, `SessionCallback`, `rename`, `SUNIONSTORE`; liệt kê key mỗi lệnh đụng tới.
2. **Đổi tên key có hash tag** cho nhóm cần nguyên tử; ghi lại quy ước.
3. **Bỏ `SELECT`:** dữ liệu ở database 1, 2 phải chuyển sang tiền tố key.
4. **Thay `KEYS`/`SCAN` một node** bằng duyệt mọi master.
5. **Chạy test tích hợp trên cluster thật** (Testcontainers với image có sẵn cluster 6 node, hoặc docker compose 6 node) trong CI.
6. **Chuyển dữ liệu:** với cache, chỉ cần trỏ ứng dụng sang cluster và chấp nhận cache nguội (nạp dần, kèm bảo vệ database ở bài 2.2); với dữ liệu phải giữ, dùng công cụ di chuyển (ví dụ `redis-cli --cluster import` từ instance cũ, hoặc RIOT) và ghi kép trong thời gian chuyển tiếp.

### 4.8 Chạy test trên cluster thật trong CI

Lỗi `CROSSSLOT` và lỗi định tuyến chỉ xuất hiện trên cluster, nên test tích hợp chạy trên Redis đơn không bắt được. ShopNow dựng cluster 6 node bằng Docker Compose trong pipeline:

```yaml
# docker-compose.redis-cluster.yml (rút gọn: lặp lại cho redis-2 .. redis-6)
services:
  redis-1:
    image: redis:7.4-alpine
    command: redis-server --port 7001 --cluster-enabled yes --cluster-node-timeout 2000
             --cluster-announce-ip 127.0.0.1 --appendonly no
    network_mode: host
  cluster-init:
    image: redis:7.4-alpine
    network_mode: host
    depends_on: [redis-1, redis-2, redis-3, redis-4, redis-5, redis-6]
    command: sh -c "sleep 3 && yes yes | redis-cli --cluster create
             127.0.0.1:7001 127.0.0.1:7002 127.0.0.1:7003
             127.0.0.1:7004 127.0.0.1:7005 127.0.0.1:7006 --cluster-replicas 1"
```

Test Spring Boot trỏ `spring.data.redis.cluster.nodes` tới `127.0.0.1:7001,127.0.0.1:7002`. Ba nhóm test chạy trên cluster này: mọi script Lua với key thật (bắt `CROSSSLOT`), các thao tác nhiều key quan trọng, và một test failover (`CLUSTER FAILOVER` trên một replica giữa lúc ghi) kiểm tra ứng dụng phục hồi trong thời gian cho phép. `network_mode: host` và `cluster-announce-ip` giúp địa chỉ node mà cluster quảng bá khớp với địa chỉ client kết nối được, một nguồn lỗi hay gặp khi chạy cluster trong container.

### 4.9 Đọc từ replica trong cluster

Mặc định, replica trong cluster trả `MOVED` về master cho cả lệnh đọc. Client muốn đọc từ replica phải gửi `READONLY` trên kết nối tới replica; Lettuce làm việc này khi cấu hình `ReadFrom`:

```java
@Bean
LettuceClientConfigurationBuilderCustomizer clusterReadFrom() {
    return builder -> builder.readFrom(ReadFrom.REPLICA_PREFERRED);
}
```

Với `redis-cache`, việc này chia tải đọc của mỗi shard cho master và replica, hữu ích khi một shard nóng về đọc. Giới hạn giống bài 3.1: dữ liệu đọc từ replica có thể chậm vài mili giây, không dùng cho dữ liệu cần read-your-writes như giỏ hàng. Có thêm lựa chọn `ReadFrom.LOWEST_LATENCY` (đọc từ node phản hồi nhanh nhất, kể cả master) và `ReadFrom.regex(...)` để ưu tiên node cùng vùng, giảm chi phí truyền dữ liệu giữa các vùng trên cloud.

### 4.10 Kiểm tra phân bố slot và tải

Sau khi tạo hoặc rebalance, ShopNow kiểm tra ba thứ:

```bash
redis-cli --cluster info 10.0.1.11:6379
# 10.0.1.11:6379 (a1b2...) -> 1203411 keys | 4096 slots | 1 slaves.
# 10.0.2.11:6379 (c3d4...) -> 1198762 keys | 4096 slots | 1 slaves.
# ...

redis-cli -c -h 10.0.1.11 CLUSTER COUNTKEYSINSLOT 1873     # số key trong một slot nghi ngờ
redis-cli --cluster call 10.0.1.11:6379 INFO stats | grep instantaneous_ops_per_sec
```

Số slot đều nhưng số key hoặc ops/s chênh lệch nhiều nghĩa là dữ liệu hoặc tải tập trung vào vài slot (hash tag quá rộng, hot key). Khi đó `rebalance` theo số slot không giúp; cần tìm slot nóng và xử lý ở thiết kế key (bài 4.1). Ghi lại bảng phân bố sau mỗi lần thay đổi topology để so sánh lần sau, kèm ngày, số master và lý do thay đổi.

## 5. Bẫy thường gặp và sự cố

### 5.1 `CROSSSLOT` ngay sau khi chuyển sang Cluster

- **Triệu chứng:** sau khi trỏ sang cluster, API giữ chỗ flash sale và API gộp giỏ hàng báo `CROSSSLOT Keys in request don't hash to the same slot`.
- **Nguyên nhân:** script và `MULTI` đụng nhiều key không có hash tag.
- **Phát hiện:** log lỗi; `CLUSTER KEYSLOT` từng key.
- **Khắc phục:** quay lại Redis đơn; đổi tên key có hash tag; di chuyển dữ liệu.
- **Phòng ngừa:** checklist mục 4.7; test CI chạy trên cluster.

### 5.2 Failover xong nhưng ứng dụng lỗi hàng phút

- **Triệu chứng:** một master chết, replica được nâng trong 6 giây, nhưng một phần request vẫn timeout trong 5 phút.
- **Nguyên nhân:** Lettuce không bật làm mới topology thích ứng; bảng slot cũ trỏ tới node chết, lệnh timeout thay vì nhận `MOVED`.
- **Phát hiện:** log ứng dụng timeout tới đúng một địa chỉ IP; `CLUSTER NODES` cho thấy IP đó đã `fail`.
- **Khắc phục:** khởi động lại ứng dụng để tải topology mới.
- **Phòng ngừa:** `spring.data.redis.lettuce.cluster.refresh.adaptive=true` và `period`; diễn tập failover.

### 5.3 Hash tag theo tenant làm một master quá tải

- **Triệu chứng:** một master 95% CPU và gần đầy bộ nhớ, hai master còn lại dưới 30%.
- **Nguyên nhân:** key dạng `report:{tenant-42}:...` gom toàn bộ dữ liệu một tenant lớn vào một slot.
- **Phát hiện:** `--cluster call ... INFO` cho thấy lệch tải; `CLUSTER COUNTKEYSINSLOT` cho slot đó rất lớn.
- **Khắc phục:** đổi hash tag sang thực thể nhỏ hơn (`{tenant-42:report-7}`), di chuyển dữ liệu; `rebalance` không giúp vì một slot không chia được.
- **Phòng ngừa:** quy ước hash tag theo thực thể nhỏ; cảnh báo chênh lệch giữa các master.

### 5.4 Mất một shard làm cả cluster dừng

- **Triệu chứng:** master và replica của một shard nằm cùng một vùng; vùng đó mất điện; toàn bộ cluster trả `CLUSTERDOWN The cluster is down`.
- **Nguyên nhân:** `cluster-require-full-coverage yes` và một dải slot không còn node nào phục vụ.
- **Phát hiện:** `CLUSTER INFO` thấy `cluster_state:fail`, `cluster_slots_fail` lớn hơn 0.
- **Khắc phục:** khôi phục node; với cache, tạm `CONFIG SET cluster-require-full-coverage no` trên các node còn lại.
- **Phòng ngừa:** master và replica của cùng shard ở khác vùng; cache dùng `cluster-require-full-coverage no`.

### 5.5 Resharding bị timeout vì big key

- **Triệu chứng:** `rebalance` dừng giữa chừng với lỗi timeout `MIGRATE`; ứng dụng có đợt trễ vài giây trên hai node.
- **Nguyên nhân:** một sorted set 800 MB trong slot đang di chuyển; `MIGRATE` chặn cả hai node trong lúc chuyển key đó.
- **Phát hiện:** log của `redis-cli --cluster`; `--bigkeys` trên node nguồn.
- **Khắc phục:** `redis-cli --cluster fix`; xử lý big key (chia nhỏ hoặc xoá) rồi chạy lại.
- **Phòng ngừa:** tìm big key trước khi resharding; giữ cấu trúc nhỏ (bài 4.1).

### 5.6 Đếm key, dọn key chỉ trên một node

- **Triệu chứng:** job dọn cache báo đã xoá xong, nhưng hai phần ba key cũ vẫn còn; báo cáo `DBSIZE` chỉ bằng một phần ba thực tế.
- **Nguyên nhân:** job chạy `SCAN`/`DBSIZE` trên node mà client kết nối, không lặp qua mọi master.
- **Phát hiện:** `--cluster call ... DBSIZE` trên mọi node.
- **Khắc phục:** chạy lại job trên từng master.
- **Phòng ngừa:** thư viện dùng chung cho thao tác quét toàn cluster; tốt hơn là đổi tiền tố phiên bản và để TTL dọn.

## 6. Trade-off, so sánh và khi nào không dùng

| Tiêu chí | Redis đơn + Sentinel | Redis Cluster |
|---|---|---|
| Dung lượng, tải ghi | Một máy | Cộng của nhiều master |
| Lệnh nhiều key, Lua, transaction | Tự do | Chỉ cùng slot |
| Database số (`SELECT`) | Có | Chỉ 0 |
| Failover | Sentinel, cả cụm | Tích hợp, theo shard |
| Vận hành | Đơn giản hơn | Resharding, cân bằng, theo dõi từng shard |
| Big key, hot key | Giới hạn bởi một máy | Vẫn giới hạn bởi một shard |

Cây quyết định: dữ liệu và tải vừa một máy với dư địa 2–3 lần → Sentinel. Không vừa, hoặc tăng trưởng sẽ vượt trong năm tới → Cluster, thiết kế key với hash tag từ đầu. Vấn đề là một key → sửa thiết kế key, không phải thêm node.

## 7. Vận hành production

| Metric | Nguồn | Cảnh báo khi |
|---|---|---|
| `cluster_state` | `CLUSTER INFO` | Khác `ok` |
| `cluster_slots_pfail`, `cluster_slots_fail` | `CLUSTER INFO` | Lớn hơn 0 |
| `cluster_known_nodes`, số master có replica | `CLUSTER NODES` | Master không có replica |
| Bộ nhớ, ops/s từng master | `INFO` qua `--cluster call` | Chênh lệch giữa các master > 50% |
| Số lần `MOVED`/`ASK` phía client | Metric client, log | Tăng kéo dài ngoài lúc resharding |
| Epoch tăng | `CLUSTER INFO` (`cluster_current_epoch`) | Tăng bất thường: failover lặp |

Checklist: tối thiểu 3 master, mỗi master có replica ở vùng khác; `cluster-node-timeout` cân nhắc giữa failover nhanh và failover nhầm (lệnh chậm có thể làm node bị coi là chết); client bật adaptive refresh; resharding giờ thấp điểm sau khi kiểm tra big key; cảnh báo lệch tải giữa các shard; diễn tập failover bằng `CLUSTER FAILOVER` trên replica (failover có kiểm soát, không mất dữ liệu) và bằng cách dừng hẳn một master (failover thật).

## 8. Góc phỏng vấn

:::interview "Redis Cluster phân phối dữ liệu bằng hash slot thế nào? `MOVED` và `ASK` khác nhau ra sao?"
Key được ánh xạ vào một trong 16.384 slot bằng `CRC16(key) mod 16384` (chỉ băm phần hash tag nếu có); mỗi slot thuộc một master. Client giữ bảng slot và gửi thẳng. `MOVED` nghĩa là slot đã thuộc node khác vĩnh viễn: client gửi lại và cập nhật bảng. `ASK` xuất hiện khi slot đang di chuyển và key đã sang node đích: client gửi `ASKING` rồi lệnh tới node đích chỉ cho lần đó, không cập nhật bảng. Slot là lớp trung gian nên thêm node chỉ di chuyển một phần slot.
:::

:::interview "Hash tag là gì? Thao tác nhiều key, transaction và Lua bị giới hạn thế nào trong Cluster?"
Hash tag là phần trong `{}` đầu tiên của key; chỉ phần đó được băm, nên các key cùng tag cùng slot. Lệnh nhiều key, `MULTI`/`EXEC`, Lua chỉ chạy khi mọi key cùng slot, nếu không lỗi `CROSSSLOT`; Lua phải nhận key qua `KEYS`. Không có `SELECT`, `SCAN` chạy theo từng node. Dùng tag theo thực thể nhỏ cần nguyên tử (một sản phẩm, một user); tag theo nhóm lớn tạo hot slot không chia được.
:::

:::interview "Sau failover hoặc resharding, ứng dụng báo lỗi hoặc gọi sai node: làm mới topology trong Lettuce thế nào?"
Lettuce giữ bảng slot trong bộ nhớ; nếu không làm mới, sau failover nó vẫn gửi tới node đã chết và timeout. Bật làm mới thích ứng (kích hoạt bởi `MOVED`, `ASK`, mất kết nối lặp lại) và định kỳ: với Spring Boot là `spring.data.redis.lettuce.cluster.refresh.adaptive=true` và `period`. Kết hợp timeout ngắn, `max-redirects` hợp lý, và diễn tập failover để đo thời gian lỗi thật.
:::

## Key takeaways

- Key → slot (`CRC16 mod 16384`, theo hash tag) → master; slot là đơn vị phân phối, di chuyển và nguyên tử nhiều key.
- `MOVED`: slot đã đổi chủ, cập nhật bảng; `ASK`: slot đang di chuyển, chỉ chuyển hướng lần này.
- Lệnh nhiều key, transaction, Lua chỉ chạy trong một slot; thiết kế hash tag theo thực thể nhỏ.
- Bật adaptive topology refresh trong Lettuce; thiếu nó, failover vài giây có thể thành lỗi hàng phút.
- Master và replica của cùng shard ở khác vùng; tìm big key trước khi resharding; theo dõi lệch tải giữa shard.
