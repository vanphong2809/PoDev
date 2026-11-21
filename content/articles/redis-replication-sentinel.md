---
id: art-redis-replication-sentinel
slug: redis-replication-sentinel
title: "Redis replication và Sentinel: failover tự động và dữ liệu bị mất"
summary: "Replication bất đồng bộ, partial và full resync, replication backlog, WAIT và min-replicas-to-write, Sentinel phát hiện lỗi và bầu master mới, split brain, kết nối Spring Boot qua Sentinel, đọc từ replica và vận hành."
topic: redis
subtopic: "High availability"
level: advanced
readTimeMin: 30
tags: [redis, replication, sentinel, failover, high-availability, psync, split-brain]
updatedAt: 2026-11-13
relatedQuestions: [q-redis-24, q-redis-25]
relatedArticles: [redis-persistence, redis-cluster-hash-slots, redis-production-operations, redis-production-incidents, redis-distributed-lock]
---

Một Redis đơn là một điểm chết của cả hệ thống: nó dừng thì session, giỏ hàng, rate limit cùng dừng. Replication cùng Sentinel cho phép một replica tự động thay master trong vài chục giây. Nhưng replication của Redis là bất đồng bộ, nên mỗi lần failover có thể mất các lệnh ghi cuối cùng, và một cấu hình sai có thể làm cụm ghi vào hai master cùng lúc. Bài này giải thích replication và Sentinel từ bên trong, cách cấu hình với Spring Boot, và cách sống chung với lượng dữ liệu có thể mất.

## 1. Tổng quan: replication và Sentinel là gì và tại sao cần

Mục này trình bày sự cố khiến ShopNow cần high availability và các lựa chọn để đạt nó.

### 1.1 Vấn đề cần giải quyết

`redis-session` của ShopNow chạy một instance trên một máy ảo. Một tối thứ sáu, máy ảo bị nhà cung cấp cloud khởi động lại vì lỗi phần cứng. Trong 25 phút (chờ máy lên, Redis nạp AOF, kỹ sư trực xác nhận), mọi người dùng bị đăng xuất, không ai đăng nhập lại được, trang thanh toán trả lỗi 500 vì rate limit gọi Redis thất bại. Doanh thu 25 phút giờ cao điểm mất trắng.

Yêu cầu sau sự cố: Redis tự phục hồi trong dưới một phút khi một máy chết, không cần người can thiệp, và đội phải biết rõ khi failover thì mất tối đa bao nhiêu dữ liệu.

### 1.2 Replication và Sentinel là gì

**Replication** là cơ chế một Redis **master** gửi liên tục mọi thay đổi sang một hoặc nhiều **replica**, để replica giữ bản sao gần như đồng thời. Replica mặc định chỉ đọc. Việc gửi là **bất đồng bộ**: master trả `OK` cho client trước khi replica nhận được lệnh.

**Redis Sentinel** là một hệ thống phân tán gồm vài process `redis-sentinel` theo dõi master và replica. Khi đa số Sentinel đồng ý master đã chết, chúng bầu một Sentinel làm leader, leader nâng một replica lên làm master mới, cấu hình các replica còn lại theo master mới, và thông báo địa chỉ mới cho client.

Phép so sánh: master là **trưởng ca** ghi sổ, replica là **phó ca** chép theo sổ của trưởng ca với độ trễ vài giây. Sentinel là **ban giám sát ba người**: khi ít nhất hai người cùng thấy trưởng ca vắng mặt, họ chỉ định phó ca chép sổ đầy đủ nhất lên thay. Những dòng trưởng ca ghi mà phó ca chưa kịp chép thì mất.

```text
              +-------------+   +-------------+   +-------------+
              | Sentinel 1  |   | Sentinel 2  |   | Sentinel 3  |
              |   (AZ a)    |   |   (AZ b)    |   |   (AZ c)    |
              +------+------+   +------+------+   +------+------+
                     |  theo dõi       |                 |
          +----------+-----------------+-----------------+
          v                            v                 v
   +-------------+  replication  +-------------+  +-------------+
   |   Master    | ------------> |  Replica 1  |  |  Replica 2  |
   |   (AZ a)    | ------------------------------> |   (AZ c)    |
   +-------------+               |   (AZ b)    |  +-------------+
          ^                      +-------------+
          | ghi và đọc
   Ứng dụng (hỏi Sentinel địa chỉ master)
```

### 1.3 Dùng để làm gì

- **Failover tự động** khi master chết: thời gian gián đoạn từ hàng chục phút xuống vài chục giây.
- **Mở rộng đọc:** chuyển lệnh đọc chịu được dữ liệu cũ sang replica.
- **Sao lưu không ảnh hưởng master:** chạy RDB, `--bigkeys`, phân tích trên replica.
- **Nâng cấp ít gián đoạn:** nâng cấp replica trước, failover có chủ đích, nâng cấp master cũ.

### 1.4 Vì sao chọn Sentinel (và khi nào không)

| Lựa chọn | Failover | Mở rộng ghi | Độ phức tạp | Hợp khi |
|---|---|---|---|---|
| Một instance | Không | Không | Thấp | Dev, cache mất được |
| Replica + failover tay | Có người can thiệp | Không | Thấp | Chấp nhận gián đoạn vài phút tới vài chục phút |
| Sentinel | Tự động | Không (một master) | Trung bình | Dataset vừa một máy, cần HA |
| Redis Cluster | Tự động, theo từng shard | Có | Cao hơn | Dataset hoặc tải ghi vượt một máy (bài 3.2) |
| Dịch vụ managed | Tự động | Tuỳ chế độ | Thấp với bạn | Không muốn tự vận hành |

Khi nào **không** dùng Sentinel: dữ liệu hoặc tải ghi vượt khả năng một máy (cần Cluster); hoặc đã dùng dịch vụ managed có failover sẵn. Và Sentinel **không** làm dữ liệu an toàn hơn: nó giảm thời gian gián đoạn, không giảm lượng dữ liệu có thể mất.

### 1.5 Bài viết này đi qua những gì

- Replication: dòng lệnh, partial và full resync, backlog, tại sao full resync có thể lặp vô hạn.
- Bất đồng bộ và mất dữ liệu: `WAIT`, `min-replicas-to-write`.
- Sentinel: phát hiện lỗi, quorum, bầu leader, chọn replica, thông báo client; split brain.
- Thực hành: cấu hình 1 master, 2 replica, 3 Sentinel; Spring Boot; đọc từ replica; diễn tập failover.
- Vận hành production và năm sự cố.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Master / replica | Node nhận ghi / node sao chép từ master | `replicaof 10.0.1.5 6379` |
| Replication ID | Định danh lịch sử dữ liệu của master | Chuỗi 40 ký tự trong `INFO replication` |
| Replication offset | Vị trí (byte) trong dòng replication | `master_repl_offset:982341` |
| Replication backlog | Bộ đệm vòng trên master giữ dòng lệnh gần nhất | `repl-backlog-size 1mb` (mặc định) |
| `PSYNC` | Lệnh replica xin đồng bộ từ một replication ID và offset | Partial hoặc full |
| Full resync | Đồng bộ lại toàn bộ bằng RDB | Replica mới, mất kết nối lâu |
| Sentinel | Process giám sát, quyết định và thực hiện failover | Cổng 26379 |
| Quorum | Số Sentinel phải đồng ý master không phản hồi để coi là chết | `sentinel monitor ... 2` |
| SDOWN / ODOWN | Một Sentinel thấy master không phản hồi / đủ quorum đồng ý | Sự kiện `+sdown`, `+odown` |
| `min-replicas-to-write` | Master từ chối ghi nếu không đủ replica còn kết nối | `1` |
| `WAIT` | Chờ tới khi N replica xác nhận đã nhận các lệnh trước đó | `WAIT 1 100` |

Mô hình tư duy: **replication là dòng lệnh có đánh số byte**. Mỗi replica biết mình đã nhận tới byte nào; master giữ đoạn cuối của dòng trong backlog. Mọi hành vi (nối lại nhanh, full resync, mất dữ liệu khi failover) đều suy ra được từ hai con số: offset của master và offset của replica.

## 3. Cơ chế hoạt động

Mục này đi theo vòng đời của một cụm: đồng bộ ban đầu, dòng lệnh, mất kết nối, master chết, Sentinel thay thế.

### 3.1 Dòng replication khi mọi thứ bình thường

1. Client gửi lệnh ghi tới master. Master thực thi, ghi lệnh vào **replication backlog** và vào output buffer của từng replica, rồi trả `OK` cho client **ngay**, không chờ replica.
2. Master gửi dòng lệnh qua kết nối replication; replica thực thi lần lượt, tăng offset của mình.
3. Mỗi giây, replica gửi `REPLCONF ACK <offset>` để master biết replica đã nhận tới đâu (dùng cho `WAIT`, `min-replicas-*`, và cột `lag` trong `INFO replication`).
4. Key hết hạn: master tự xoá rồi gửi `DEL` sang replica; replica không tự xoá key (bài 1.1). Lệnh Lua được gửi dưới dạng các lệnh ghi thực tế (bài 2.3).

Replica mặc định `replica-read-only yes`. Khi mất kết nối với master, `replica-serve-stale-data yes` (mặc định) cho phép replica tiếp tục trả lời lệnh đọc bằng dữ liệu cũ.

**Hệ quả thực tế:** trong điều kiện bình thường, độ trễ replication là vài mili giây, nhưng không có bảo đảm nào; bất kỳ lệnh nào đã trả `OK` đều có thể chưa có trên replica.

### 3.2 Partial resync, full resync và backlog

Khi replica kết nối lại (sau mất mạng, sau khi khởi động lại), nó gửi `PSYNC <replication-id> <offset+1>`:

1. Nếu master có cùng replication ID và đoạn dòng lệnh từ offset đó vẫn còn trong backlog, master gửi phần thiếu: **partial resync**, nhanh và rẻ.
2. Nếu không (backlog đã bị ghi đè vì mất kết nối quá lâu, hoặc replication ID khác), master trả `FULLRESYNC`:
   - Master fork tạo RDB (ghi ra đĩa, hoặc gửi thẳng qua socket với `repl-diskless-sync yes`, mặc định từ Redis 7.0).
   - Trong lúc đó, lệnh ghi mới được giữ trong **output buffer của replica** trên master.
   - Replica nhận RDB, xoá dữ liệu cũ, nạp RDB (trong lúc nạp, nó trả `LOADING` hoặc dữ liệu cũ tuỳ cấu hình), rồi nhận phần lệnh đã đệm.
3. Từ Redis 4.0 (PSYNC2), sau failover, replica được nâng lên giữ replication ID cũ dưới dạng ID thứ hai, nên các replica khác có thể partial resync với master mới thay vì full resync.

Sơ đồ dưới so sánh hai trường hợp, và cho thấy vì sao full resync có thể lặp:

```flow
title: Partial resync khi mất kết nối ngắn, full resync khi backlog đã trôi qua
actors: Replica, Master, Backlog 1 MB
Replica -x Master: mất mạng 3 giây | Master vẫn nhận ghi.
Replica -> Master: PSYNC replid offset 5000001 | Kết nối lại.
Master -> Backlog 1 MB: còn đoạn từ 5000001? | 3 giây × 200 KB/s = 600 KB: còn.
Master --> Replica: CONTINUE + 600 KB lệnh thiếu | Partial resync: xong trong mili giây.
Replica -x Master: mất mạng 90 giây | 90 giây × 200 KB/s = 18 MB, vượt backlog.
Replica -> Master: PSYNC replid offset 5600001
Master --> Replica: FULLRESYNC, fork, gửi RDB 8 GB | Mất vài phút; lệnh mới dồn vào output buffer.
Master -x Replica: output buffer vượt 256 MB, ngắt kết nối | Giới hạn client-output-buffer-limit replica.
Replica -> Master: PSYNC lại, lại FULLRESYNC | Vòng lặp: không bao giờ đồng bộ xong.
```

Hai tham số quyết định:

- `repl-backlog-size` (mặc định 1 MB): quá nhỏ cho hầu hết production. Công thức thô: tốc độ ghi (byte/giây) × thời gian mất kết nối muốn chịu được. 200 KB/s × 60 giây ≈ 12 MB; nhiều đội đặt 64–256 MB.
- `client-output-buffer-limit replica 256mb 64mb 60` (mặc định): output buffer của replica vượt 256 MB, hoặc vượt 64 MB liên tục 60 giây, thì master ngắt kết nối. Nếu thời gian tạo và gửi RDB cộng thời gian replica nạp RDB dài hơn mức buffer chịu được với tốc độ ghi hiện tại, full resync **không bao giờ xong**.

**Hệ quả thực tế:** tăng `repl-backlog-size` và giới hạn output buffer replica theo tốc độ ghi thật; full resync lặp lại trong log (`Connection with replica ... lost` ngay sau `Synchronization with replica ... succeeded` không xuất hiện) là sự cố phải xử lý ngay, vì trong lúc đó bạn không có replica dùng được.

### 3.3 Bất đồng bộ nghĩa là mất ghi khi failover

Vì master trả `OK` trước khi replica nhận, luôn có một **cửa sổ** dữ liệu tồn tại trên master mà chưa có trên replica. Master chết lúc đó, replica được nâng lên, các lệnh trong cửa sổ mất vĩnh viễn, dù client đã nhận `OK`.

Redis có hai công cụ thu hẹp cửa sổ, không có công cụ nào đóng hẳn:

- **`WAIT numreplicas timeout`**: client gọi sau lệnh ghi; Redis chặn client đó tới khi ít nhất `numreplicas` replica xác nhận offset hiện tại, hoặc hết `timeout` mili giây; trả về số replica đã xác nhận. Lệnh ghi **không** bị huỷ nếu chưa đủ replica; client chỉ biết để quyết định. Và Sentinel có thể nâng một replica **khác** replica đã xác nhận. `WAITAOF` (Redis 7.2) chờ thêm việc fsync AOF.
- **`min-replicas-to-write N` + `min-replicas-max-lag S`**: master từ chối ghi (lỗi `NOREPLICAS`) nếu số replica có ACK trong vòng `S` giây nhỏ hơn `N`. Giới hạn lượng ghi một master bị cô lập có thể nhận (mục 3.6), đổi lại master không còn ghi được khi replica chết.

**Hệ quả thực tế:** Redis với replication là **AP** theo nghĩa thực dụng: ưu tiên sẵn sàng, chấp nhận mất các ghi gần nhất. Dữ liệu không được mất phải có nguồn sự thật ở database.

### 3.4 Sentinel phát hiện lỗi

Mỗi Sentinel gửi `PING` tới master, replica và các Sentinel khác mỗi giây, và lấy `INFO` định kỳ để biết topology. Các bước khi master chết:

1. Master không trả lời hợp lệ trong `down-after-milliseconds` (mặc định 30.000 ms). Sentinel đó đánh dấu **SDOWN** (subjectively down) và phát sự kiện `+sdown`.
2. Sentinel hỏi các Sentinel khác (`SENTINEL is-master-down-by-addr`). Khi số Sentinel thấy SDOWN đạt **quorum**, master thành **ODOWN** (objectively down).
3. Để thực hiện failover, một Sentinel phải được **bầu làm leader** cho lần failover đó, với phiếu của **đa số** Sentinel (không phải chỉ quorum) trong một **epoch** mới. Ví dụ 3 Sentinel, quorum 2: cần 2 Sentinel thấy ODOWN, và cần 2/3 Sentinel bỏ phiếu cho leader.

Điểm hay bị hiểu sai: quorum chỉ quyết định **phát hiện**; quyền **thực hiện** failover luôn cần đa số. 2 Sentinel với quorum 1 có thể phát hiện, nhưng khi một Sentinel chết cùng máy với master, Sentinel còn lại không có đa số để failover.

**Hệ quả thực tế:** chạy ít nhất 3 Sentinel trên 3 máy (tốt nhất 3 vùng sẵn sàng) độc lập về lỗi, quorum 2. `down-after-milliseconds` nhỏ thì failover nhanh nhưng dễ failover nhầm khi mạng chập chờn hoặc master bị chặn bởi lệnh chậm (bài 2.1).

### 3.5 Sentinel thực hiện failover

Leader chọn replica theo thứ tự:

1. Loại replica mất kết nối với master quá lâu (dữ liệu quá cũ) và replica có `replica-priority 0` (không bao giờ được nâng).
2. Ưu tiên `replica-priority` nhỏ hơn.
3. Cùng priority thì ưu tiên **replication offset lớn hơn** (nhiều dữ liệu hơn).
4. Vẫn bằng nhau thì chọn run ID nhỏ hơn theo thứ tự từ điển.

Rồi leader gửi `REPLICAOF NO ONE` cho replica được chọn, chờ nó thành master, gửi `REPLICAOF <master mới>` cho các replica khác (`parallel-syncs`, mặc định 1, quyết định bao nhiêu replica đồng bộ lại cùng lúc), cập nhật cấu hình, phát `+switch-master`. Master cũ khi quay lại được biến thành replica của master mới.

Sơ đồ dưới đi qua một failover và chỉ ra chỗ dữ liệu mất:

```flow
title: Sentinel failover: lệnh ghi cuối của master cũ bị mất
actors: Ứng dụng, Master cũ, Sentinel (leader), Replica 1
Ứng dụng -> Master cũ: HSET cart:user:42 sku-9 1 | Master trả OK ngay.
Master cũ -x Replica 1: lệnh chưa kịp gửi sang | Master chết đúng lúc này.
Sentinel (leader) -> Sentinel (leader): 30 giây không phản hồi: SDOWN, đủ quorum: ODOWN, được bầu leader
Sentinel (leader) -> Replica 1: REPLICAOF NO ONE | Replica có offset lớn nhất được chọn.
Replica 1 --> Sentinel (leader): đã là master
Sentinel (leader) -> Ứng dụng: +switch-master (client hỏi lại địa chỉ) | Ứng dụng kết nối master mới.
Ứng dụng -> Replica 1: HGET cart:user:42 sku-9 | Trả nil: lệnh đã nhận OK nhưng mất.
Master cũ -> Replica 1: khởi động lại, bị Sentinel chuyển thành replica | Dữ liệu riêng của nó bị ghi đè.
note: Thời gian gián đoạn ≈ down-after-milliseconds + bầu leader + client kết nối lại
```

**Hệ quả thực tế:** tổng thời gian gián đoạn thường là `down-after-milliseconds` cộng vài giây; đặt 5.000–10.000 ms là phổ biến khi mạng ổn định. Ứng dụng phải chịu được khoảng đó (timeout, retry có giới hạn, đường lui).

### 3.6 Split brain

Mạng chia đôi: master ở một phía cùng một số client, đa số Sentinel và replica ở phía kia.

1. Phía đa số không thấy master, failover, nâng replica thành master mới.
2. Phía thiểu số, master cũ **vẫn chạy và vẫn nhận ghi** từ client cùng phía, vì nó không biết mình đã bị thay.
3. Mạng nối lại: Sentinel biến master cũ thành replica của master mới; mọi lệnh ghi vào master cũ trong thời gian chia đôi **bị xoá**.

`min-replicas-to-write 1` với `min-replicas-max-lag 10` giới hạn tổn thất: sau tối đa 10 giây không có replica nào xác nhận, master cũ từ chối ghi. Cái giá: nếu cả hai replica cùng chết (hoặc bảo trì), master cũng ngừng nhận ghi dù vẫn khoẻ.

**Hệ quả thực tế:** với dữ liệu người dùng thấy (giỏ hàng, session), bật `min-replicas-to-write 1` và chạy 2 replica để một replica chết không làm dừng ghi.

### 3.7 Client tìm master như thế nào

Ứng dụng không cấu hình địa chỉ master cố định. Client hỗ trợ Sentinel làm như sau:

1. Kết nối một Sentinel trong danh sách, gửi `SENTINEL GET-MASTER-ADDR-BY-NAME shopnow-cart`, nhận IP và cổng master.
2. Kết nối master, kiểm tra bằng `ROLE` rằng đó đúng là master.
3. Subscribe kênh `+switch-master` trên Sentinel (hoặc kiểm tra định kỳ); khi master đổi, đóng kết nối cũ và kết nối master mới.

Dịch vụ managed thường dùng cách khác: một **DNS endpoint** luôn trỏ tới master hiện tại. Khi đó client phải không cache DNS quá lâu (JVM có `networkaddress.cache.ttl`) và phải phát hiện được kết nối cũ đã chết (sự cố ở bài 4.2).

**Hệ quả thực tế:** client không biết Sentinel (cấu hình host cố định) sẽ tiếp tục ghi vào master cũ hoặc lỗi mãi sau failover; đây là nguyên nhân phổ biến khiến "Sentinel failover thành công nhưng ứng dụng vẫn chết".

## 4. Sử dụng trong thực tế

Mục này dựng cụm `redis-cart` của ShopNow: 1 master, 2 replica, 3 Sentinel trên 3 vùng, và kết nối Spring Boot.

### 4.1 Topology và lý do

```text
   AZ a                      AZ b                      AZ c
   +------------------+      +------------------+      +------------------+
   | redis-cart-0     |      | redis-cart-1     |      | redis-cart-2     |
   | master           |      | replica          |      | replica          |
   | sentinel-0       |      | sentinel-1       |      | sentinel-2       |
   +------------------+      +------------------+      +------------------+
```

- **Ba vùng:** một vùng mất hẳn thì vẫn còn 2/3 Sentinel (đa số) và ít nhất một replica.
- **Hai replica:** một replica bảo trì hoặc chết thì vẫn còn một, `min-replicas-to-write 1` không chặn ghi.
- **Sentinel chạy cùng máy Redis:** đơn giản; nếu muốn tách lỗi tốt hơn, chạy Sentinel trên máy ứng dụng hoặc máy riêng. Không chạy cả 3 Sentinel trên cùng một máy hay một vùng.

### 4.2 Cấu hình Redis và Sentinel

Cấu hình chung cho cả ba node Redis (replica thêm dòng `replicaof`):

```text
# redis.conf (cả ba node)
bind 0.0.0.0
protected-mode yes
requirepass ${REDIS_PASSWORD}
masterauth ${REDIS_PASSWORD}            # replica dùng để xác thực với master (sau failover node nào cũng có thể là replica)
repl-backlog-size 128mb                 # chịu mất kết nối khoảng 10 phút ở 200 KB/s
client-output-buffer-limit replica 512mb 128mb 120
min-replicas-to-write 1
min-replicas-max-lag 10
appendonly yes
appendfsync everysec

# chỉ trên redis-cart-1 và redis-cart-2 lúc khởi tạo
replicaof redis-cart-0.shopnow.internal 6379
```

Cấu hình Sentinel (giống nhau trên ba máy; Sentinel tự ghi lại file khi topology đổi, nên file phải ghi được):

```text
# sentinel.conf
port 26379
sentinel monitor shopnow-cart redis-cart-0.shopnow.internal 6379 2
sentinel auth-pass shopnow-cart ${REDIS_PASSWORD}
sentinel down-after-milliseconds shopnow-cart 5000
sentinel failover-timeout shopnow-cart 60000
sentinel parallel-syncs shopnow-cart 1
sentinel resolve-hostnames yes            # Redis 6.2+: cho phép dùng hostname thay IP
sentinel announce-hostnames yes
```

Quyết định: quorum 2 trên 3 Sentinel; `down-after-milliseconds 5000` vì mạng nội bộ ổn định và đội muốn gián đoạn dưới 15 giây, đã đo rằng không có lệnh nào chạy quá 1 giây (nếu có `KEYS` hay script dài, 5 giây có thể gây failover nhầm). `failover-timeout 60000` giới hạn thời gian cho một lần failover và khoảng cách giữa hai lần thử. Trong Docker hay Kubernetes với NAT, thêm `replica-announce-ip`/`sentinel announce-ip` để Sentinel quảng bá địa chỉ client thật sự kết nối được.

### 4.3 Spring Boot kết nối qua Sentinel

```yaml
spring:
  data:
    redis:
      password: ${REDIS_PASSWORD}       # mật khẩu của node Redis
      timeout: 500ms
      connect-timeout: 1s
      sentinel:
        master: shopnow-cart
        nodes: sentinel-0.shopnow.internal:26379,sentinel-1.shopnow.internal:26379,sentinel-2.shopnow.internal:26379
        password: ${SENTINEL_PASSWORD:}  # nếu Sentinel có requirepass riêng (Boot 2.5+)
```

Spring Boot tạo `LettuceConnectionFactory` với cấu hình Sentinel. Lettuce hỏi Sentinel địa chỉ master, lắng nghe thông báo của Sentinel, và kết nối lại master mới khi failover. Không có `host`/`port` trong cấu hình: nếu còn, đó là dấu hiệu ai đó cấu hình nhầm sang chế độ một node.

Kiểm chứng sau khi deploy: log khởi động của Lettuce có dòng kết nối Sentinel; `CLIENT LIST` trên master thấy các kết nối của ứng dụng; trên Sentinel, `SENTINEL MASTER shopnow-cart` cho `num-slaves 2`, `num-other-sentinels 2`, `quorum 2`.

### 4.4 Đọc từ replica: khi nào và khi nào không

Lettuce hỗ trợ chọn node đọc qua `ReadFrom`. ShopNow chỉ chuyển đọc sang replica cho cluster cache (dữ liệu lệch vài ms vô hại), không cho giỏ hàng:

```java
@Bean
LettuceClientConfigurationBuilderCustomizer readFromReplica() {
    return builder -> builder.readFrom(ReadFrom.REPLICA_PREFERRED);   // đọc replica, không có thì master
}
```

Vấn đề chính của đọc từ replica là **mất read-your-writes**: khách thêm sản phẩm vào giỏ (ghi master), trang tải lại ngay (đọc replica), sản phẩm chưa có. Với giỏ hàng, lỗi này nhìn thấy được và gây khiếu nại. Các lựa chọn: đọc master cho dữ liệu vừa ghi (mặc định, đơn giản nhất), hoặc đọc replica chỉ cho trang không phụ thuộc thao tác vừa làm. Đọc từ replica cũng không giúp nếu tải ghi mới là nút cổ chai.

### 4.5 `WAIT` cho thao tác quan trọng

Khi khách bấm "đặt hàng", giỏ hàng được chụp lại vào key `checkout:{id}` trước khi chuyển sang thanh toán. Mất key này sau failover là lỗi nghiêm trọng, nên ShopNow chờ ít nhất một replica xác nhận:

```java
public void snapshotCart(long userId, String checkoutId) {
    redis.execute((RedisCallback<Void>) conn -> {
        byte[] key = ("checkout:" + checkoutId).getBytes(StandardCharsets.UTF_8);
        conn.hashCommands().hMSet(key, cartFields(userId));
        conn.keyCommands().expire(key, 3600);
        Long acked = (Long) conn.execute("WAIT", "1".getBytes(), "200".getBytes()); // 1 replica, 200 ms
        if (acked == null || acked < 1) {
            metrics.counter("redis.wait.not_replicated").increment();
            persistCheckoutToDatabase(checkoutId, userId);   // đường lui: ghi bản bền
        }
        return null;
    });
}
```

`WAIT` phải chạy trên cùng kết nối với lệnh ghi; `RedisCallback` bảo đảm điều đó. Không đủ replica xác nhận trong 200 ms thì ghi thêm vào database, thay vì giả vờ an toàn. Cái giá là độ trễ thêm khoảng một round trip replication cho mỗi lần đặt hàng; không dùng `WAIT` cho mọi lệnh ghi.

### 4.6 Diễn tập failover

Failover chưa từng diễn tập là failover chưa chắc chạy. ShopNow diễn tập hằng tháng trên staging và mỗi quý trên production (giờ thấp điểm):

```bash
# 1. Failover có chủ đích: Sentinel nâng replica mà không cần master chết
redis-cli -p 26379 SENTINEL FAILOVER shopnow-cart

# 2. Giả lập master treo (không chết hẳn): master không trả lời 30 giây
redis-cli -h redis-cart-0 DEBUG SLEEP 30        # cần enable-debug-command, chỉ trên staging

# 3. Theo dõi sự kiện trên Sentinel trong lúc diễn tập
redis-cli -p 26379 PSUBSCRIBE '*'
# +sdown master shopnow-cart ... / +odown ... / +elected-leader ... / +switch-master ...

# 4. Kiểm tra kết quả
redis-cli -p 26379 SENTINEL GET-MASTER-ADDR-BY-NAME shopnow-cart
```

Đo ba con số trong lúc chạy một client ghi liên tục: **thời gian gián đoạn** (từ lỗi đầu tiên tới lệnh thành công đầu tiên ở phía ứng dụng), **số lệnh ghi mất** (so sánh bộ đếm phía client với giá trị trên master mới), và **số lỗi ứng dụng trả cho người dùng**. Lần diễn tập đầu ở ShopNow phát hiện một service cũ còn cấu hình `host` cố định, vẫn kết nối master cũ (đã thành replica) và nhận lỗi `READONLY You can't write against a read only replica` suốt 20 phút.

### 4.7 Theo dõi replication

```bash
redis-cli -h redis-cart-0 INFO replication
role:master
connected_slaves:2
slave0:ip=10.0.2.11,port=6379,state=online,offset=88231009,lag=0
slave1:ip=10.0.3.12,port=6379,state=online,offset=88230512,lag=1
master_repl_offset:88231009
repl_backlog_size:134217728
```

Độ trễ tính bằng byte là `master_repl_offset - offset` của từng replica (ở trên: 0 và 497 byte); `lag` là số giây từ ACK cuối. Các cảnh báo: `connected_slaves` nhỏ hơn 2; `lag` lớn hơn 5 giây; trạng thái replica không phải `online` (ví dụ `wait_bgsave`, `send_bulk` kéo dài là đang full resync); `sync_full` trong `INFO stats` tăng (đếm số lần full resync). Trên replica, `master_link_status:down` và `master_last_io_seconds_ago` lớn là dấu hiệu mất kết nối.

### 4.8 Nâng cấp phiên bản ít gián đoạn

Quy trình nâng cấp Redis 7.2 lên 7.4 cho cụm Sentinel:

1. Nâng cấp từng replica: dừng, thay binary hoặc image, khởi động, chờ `master_link_status:up` và offset bắt kịp.
2. `SENTINEL FAILOVER shopnow-cart` để một replica đã nâng cấp thành master (gián đoạn vài giây).
3. Nâng cấp master cũ (giờ là replica).
4. Nâng cấp Sentinel từng cái một, chờ `SENTINEL MASTER` thấy đủ `num-other-sentinels` trước khi làm cái tiếp theo.

Replica phiên bản mới nhận dòng replication từ master phiên bản cũ được; chiều ngược lại (master mới, replica cũ) không được bảo đảm, vì vậy luôn nâng replica trước.

### 4.9 Ứng dụng sống qua 10–15 giây failover

Sentinel làm phần của nó trong khoảng 10 giây; phần còn lại là ứng dụng phải chịu được khoảng đó mà không làm người dùng thấy lỗi hàng loạt. ShopNow phân loại lệnh Redis theo cách xử lý khi lỗi:

| Loại thao tác | Ví dụ | Khi Redis lỗi |
|---|---|---|
| Đọc cache | Trang sản phẩm | Coi như miss, đọc database (bài 1.3) |
| Ghi idempotent | `HSET` giỏ hàng một field với giá trị tuyệt đối | Retry 3 lần, backoff 200 ms → 1,6 giây |
| Ghi không idempotent | `HINCRBY` số lượng, `INCR` bộ đếm | Không retry mù; trả lỗi rõ ràng cho người dùng thử lại |
| Kiểm tra bảo vệ | Rate limit, khoá idempotency | Chọn fail-open hoặc fail-closed theo rủi ro (`distributed-rate-limiter`) |

Retry cho ghi idempotent dùng Resilience4j, chỉ với lỗi kết nối và timeout:

```java
RetryConfig redisRetry = RetryConfig.custom()
    .maxAttempts(4)                                              // 1 lần đầu + 3 lần thử lại
    .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(Duration.ofMillis(200), 2.0))
    .retryExceptions(RedisConnectionFailureException.class, QueryTimeoutException.class)
    .build();
Retry retry = Retry.of("redis-cart-write", redisRetry);

public void setQuantity(long userId, String sku, int qty) {
    Retry.decorateRunnable(retry, () ->
        redis.opsForHash().put("cart:user:" + userId, sku, Integer.toString(qty))).run();
}
```

Vì sao `setQuantity` thay vì `addItem`: đặt số lượng tuyệt đối (`HSET`) chạy hai lần vẫn cho cùng kết quả, còn `HINCRBY` chạy lại sau một lần "timeout nhưng thực ra đã thành công" sẽ cộng hai lần. Giao diện giỏ hàng ShopNow vì vậy gửi số lượng mong muốn thay vì "+1". Backoff ngẫu nhiên tránh mọi instance thử lại cùng một khoảnh khắc khi master mới vừa lên. Tổng thời gian thử khoảng 1,5 giây không phủ hết 10 giây failover; phần còn lại người dùng thấy thông báo "đang bận, thử lại sau ít giây", chấp nhận được với tần suất failover vài lần mỗi năm.

Một điểm dễ bỏ sót: khi Redis không kết nối được, Lettuce mặc định **giữ lệnh trong hàng đợi** và chờ kết nối lại (tới khi hết command timeout), thay vì từ chối ngay. Với `spring.data.redis.timeout: 500ms`, mỗi lệnh chờ tối đa 500 ms, chấp nhận được. Bài vận hành (4.2) nói thêm về `disconnectedBehavior` và giới hạn hàng đợi khi mất kết nối kéo dài.

## 5. Bẫy thường gặp và sự cố

### 5.1 Failover làm mất các lệnh ghi đã nhận OK

- **Triệu chứng:** sau một lần failover, vài khách báo giỏ hàng mất sản phẩm vừa thêm; log ứng dụng ghi thao tác thành công.
- **Nguyên nhân:** replication bất đồng bộ; lệnh ghi trong cửa sổ chưa sang replica mất khi master chết.
- **Phát hiện:** so sánh `master_repl_offset` cuối cùng của master cũ (trong log hoặc metric) với offset của replica được nâng; log Sentinel `+switch-master`.
- **Khắc phục:** không khôi phục được từ Redis; thông báo người dùng nếu cần.
- **Phòng ngừa:** chấp nhận có chủ đích và ghi vào tài liệu; dùng `WAIT` hoặc database cho thao tác không được mất; `min-replicas-to-write` để giới hạn trường hợp master cô lập.

### 5.2 Full resync lặp vô hạn

- **Triệu chứng:** replica liên tục ở trạng thái đồng bộ, CPU và mạng của master cao, master fork liên tục; log master có `Client ... scheduled to be closed ASAP for overcoming of output buffer limits` cho kết nối replica.
- **Nguyên nhân:** dataset lớn và tốc độ ghi cao; trong thời gian tạo, gửi và nạp RDB, output buffer replica vượt giới hạn, master ngắt, replica xin full resync lại.
- **Phát hiện:** `sync_full` tăng liên tục; `INFO replication` thấy replica không bao giờ `online`.
- **Khắc phục:** tăng `client-output-buffer-limit replica` (tạm thời bằng `CONFIG SET`), đồng bộ lúc tải ghi thấp.
- **Phòng ngừa:** tính giới hạn buffer theo tốc độ ghi × thời gian full sync; tăng `repl-backlog-size`; giữ dataset mỗi instance vừa phải.

### 5.3 Split brain ghi vào master cũ

- **Triệu chứng:** sau một sự cố mạng giữa hai vùng, dữ liệu một số người dùng "quay ngược" về trạng thái 2 phút trước.
- **Nguyên nhân:** master bị cô lập cùng một phần ứng dụng tiếp tục nhận ghi; khi mạng nối lại, nó bị biến thành replica và dữ liệu ghi trong thời gian cô lập bị xoá.
- **Phát hiện:** log Sentinel `+switch-master` trong khi master cũ vẫn có kết nối client ghi; log master cũ có `MASTER <-> REPLICA sync` khi nối lại.
- **Khắc phục:** không khôi phục được tự động.
- **Phòng ngừa:** `min-replicas-to-write 1`, `min-replicas-max-lag 10`; Sentinel phân bố đủ vùng.

### 5.4 Sentinel failover xong nhưng ứng dụng vẫn lỗi

- **Triệu chứng:** Sentinel báo `+switch-master` thành công trong 15 giây, một service vẫn báo `READONLY` hoặc timeout trong hàng chục phút.
- **Nguyên nhân:** service cấu hình `host` cố định (hoặc dùng DNS bị JVM cache), không dùng client hỗ trợ Sentinel; hoặc kết nối TCP tới master cũ "chết im lặng" và client chờ timeout TCP của hệ điều hành.
- **Phát hiện:** `CLIENT LIST` trên master mới không có kết nối của service đó; log service có `READONLY You can't write against a read only replica`.
- **Khắc phục:** khởi động lại service.
- **Phòng ngừa:** mọi service dùng cấu hình Sentinel; diễn tập failover kiểm tra từng service; cấu hình keepalive và timeout phía client (bài 4.2).

### 5.5 Hai Sentinel, quorum 1: không failover được hoặc failover nhầm

- **Triệu chứng:** máy chạy master và một Sentinel chết, Sentinel còn lại ghi `+odown` nhưng không bao giờ `+switch-master`; hoặc ngược lại, một Sentinel bị mất mạng tự quyết định master chết.
- **Nguyên nhân:** chỉ 2 Sentinel: failover cần đa số (2/2), mất một là không đủ; quorum 1 làm một Sentinel đơn lẻ đủ để coi master là chết.
- **Phát hiện:** `SENTINEL CKQUORUM shopnow-cart` báo không đủ Sentinel để đạt đa số.
- **Khắc phục:** thêm Sentinel thứ ba, failover thủ công nếu đang có sự cố (`REPLICAOF NO ONE` trên replica và cập nhật client).
- **Phòng ngừa:** luôn số lẻ, ít nhất 3, trên các miền lỗi khác nhau; kiểm tra `SENTINEL CKQUORUM` trong giám sát.

## 6. Trade-off, so sánh và khi nào không dùng

| Tiêu chí | Sentinel | Redis Cluster | Managed (ví dụ ElastiCache Multi-AZ) |
|---|---|---|---|
| Mở rộng ghi | Không | Có, theo shard | Tuỳ chế độ cluster |
| Failover | Tự động, cả cụm | Tự động, theo shard | Tự động |
| Thao tác nhiều key, Lua | Tự do | Chỉ cùng slot | Tuỳ chế độ |
| Client | Cần hỗ trợ Sentinel | Cần hỗ trợ Cluster | Endpoint DNS |
| Mất dữ liệu khi failover | Có thể | Có thể | Có thể (trừ dịch vụ ghi log bền như MemoryDB) |

Cây quyết định: dataset vừa một máy, cần HA, đội tự vận hành → Sentinel. Dataset hoặc tải ghi vượt một máy → Cluster. Không muốn vận hành → managed, nhưng vẫn phải hiểu cửa sổ mất dữ liệu và hành vi client khi failover.

## 7. Vận hành production

**Metric và cảnh báo:**

| Metric | Nguồn | Cảnh báo khi |
|---|---|---|
| `connected_slaves` | `INFO replication` (master) | Nhỏ hơn số replica mong đợi |
| Độ trễ byte, `lag` | `INFO replication` | `lag` > 5 giây kéo dài |
| `sync_full`, `sync_partial_err` | `INFO stats` | Tăng ngoài lúc thêm replica |
| `master_link_status` | `INFO replication` (replica) | `down` |
| Sự kiện Sentinel | Kênh `+sdown`, `+odown`, `+switch-master` | Bất kỳ `+switch-master` nào (thông báo, không phải lỗi) |
| `SENTINEL CKQUORUM` | Sentinel | Không đạt đa số |
| Lỗi `READONLY`, `NOREPLICAS` | Log ứng dụng | Bất kỳ |

**Checklist cấu hình:** ít nhất 3 Sentinel trên 3 miền lỗi; `masterauth` trên mọi node; `repl-backlog-size` và `client-output-buffer-limit replica` tính theo tốc độ ghi; `min-replicas-to-write` cho dữ liệu người dùng; persistence theo bài 2.4 (đặc biệt không để master không persistence tự khởi động lại); mọi client dùng cấu hình Sentinel; diễn tập failover định kỳ; ghi lại số đo thời gian gián đoạn và lượng dữ liệu mất trong tài liệu vận hành.

**Khi failover xảy ra lúc 3 giờ sáng:** kiểm tra `SENTINEL GET-MASTER-ADDR-BY-NAME`; kiểm tra master mới có `connected_slaves` đủ; xem lý do master cũ chết (log hệ thống, OOM, máy chủ); xác nhận mọi service đã kết nối master mới (`CLIENT LIST`, tỉ lệ lỗi); ghi lại offset trước và sau để ước lượng dữ liệu mất.

## 8. Góc phỏng vấn

:::interview "Replication của Redis là bất đồng bộ: vì sao failover có thể mất dữ liệu? `min-replicas-to-write` và `WAIT` giúp gì?"
Master trả `OK` trước khi replica nhận lệnh, nên luôn có cửa sổ ghi chỉ tồn tại trên master; master chết lúc đó thì replica được nâng không có các lệnh ấy. `WAIT N timeout` chặn client tới khi N replica xác nhận, cho client biết để quyết định, nhưng không huỷ lệnh và Sentinel có thể nâng replica khác. `min-replicas-to-write` làm master từ chối ghi khi không đủ replica còn ACK gần đây, giới hạn lượng ghi bị mất khi master bị cô lập (split brain), đổi lại master ngừng ghi khi replica chết. Không công cụ nào biến Redis thành hệ thống không mất ghi.
:::

:::interview "Sentinel phát hiện lỗi và failover thế nào? Ứng dụng Spring kết nối qua Sentinel ra sao?"
Mỗi Sentinel ping master; quá `down-after-milliseconds` thì SDOWN; đủ quorum thì ODOWN; một Sentinel phải được đa số bầu làm leader trong epoch mới; leader chọn replica theo priority, offset, run ID, gửi `REPLICAOF NO ONE`, cấu hình replica khác theo master mới, phát `+switch-master`. Cần ít nhất 3 Sentinel trên các miền lỗi khác nhau. Spring Boot cấu hình `spring.data.redis.sentinel.master` và `nodes`, không cấu hình `host`; Lettuce hỏi Sentinel địa chỉ master và tự kết nối lại khi failover.
:::

## Key takeaways

- Replication bất đồng bộ: lệnh đã `OK` có thể mất khi failover; dữ liệu không được mất phải có nguồn sự thật ở database.
- Partial resync cần backlog đủ lớn; full resync có thể lặp vô hạn nếu output buffer replica quá nhỏ.
- Sentinel cần ít nhất 3 process trên các miền lỗi khác nhau: quorum để phát hiện, đa số để failover.
- `min-replicas-to-write` giới hạn split brain; `WAIT` cho thao tác quan trọng, kèm đường lui.
- Mọi client phải dùng cấu hình Sentinel; diễn tập failover để đo gián đoạn và dữ liệu mất thật.
