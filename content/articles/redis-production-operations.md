---
id: art-redis-production-operations
slug: redis-production-operations
title: "Vận hành Redis production: giám sát, timeout, kết nối, bảo mật và dung lượng"
summary: "Metric và cảnh báo cho Redis, điều tra timeout hàng loạt từ client tới server, bão kết nối và cấu hình Lettuce cho production, kernel, ACL và TLS, Redis lộ ra Internet, ước lượng dung lượng, nâng cấp và dịch vụ managed."
topic: redis
subtopic: "Vận hành"
level: expert
readTimeMin: 33
tags: [redis, operations, monitoring, lettuce, timeout, acl, tls, capacity-planning]
updatedAt: 2026-11-14
relatedQuestions: [q-redis-33, q-redis-34, q-redis-38]
relatedArticles: [redis-performance-internals, redis-memory-eviction, redis-replication-sentinel, redis-production-incidents, spring-boot-production, spring-data-redis-basics, redis-java-clients]
---

Redis ít khi tự hỏng; nó hỏng vì cách được cấu hình, kết nối và giám sát. Phần lớn sự cố Redis trên production bắt đầu bằng cùng một triệu chứng ở phía ứng dụng: timeout hàng loạt, và đội trực mất nửa giờ để biết lỗi nằm ở client, ở mạng, ở một lệnh chậm hay ở hệ điều hành. Bài này là sổ tay vận hành: cần đo gì, cảnh báo khi nào, cấu hình client và server ra sao để sự cố nhỏ không lan rộng, bảo mật Redis thế nào, và quy trình điều tra từng bước.

## 1. Tổng quan: vận hành Redis production là gì và tại sao cần

Mục này kể ba sự cố vận hành của ShopNow và phạm vi của việc vận hành Redis.

### 1.1 Vấn đề cần giải quyết

Ba sự cố trong nửa năm, không sự cố nào do một lệnh Redis sai:

- Sau một lần bảo trì, `redis-session` khởi động lại. 300 pod ứng dụng kết nối lại trong cùng một giây, Redis chạm giới hạn kết nối, một phần pod liên tục nhận lỗi, thử lại ngay, và tình trạng kéo dài 6 phút dù Redis hoàn toàn khoẻ.
- Sau một lần failover của dịch vụ managed, một nửa số pod báo timeout liên tục trong khoảng 15 phút rồi tự hết, nửa còn lại bình thường.
- Một Redis dev được mở ra Internet "tạm thời" để đối tác thử tích hợp; hai ngày sau máy chủ bị cài phần mềm đào tiền ảo.

### 1.2 Vận hành Redis production là gì

**Vận hành Redis production** là tập hợp các việc giữ Redis sẵn sàng, nhanh và an toàn trong suốt vòng đời: **giám sát** (metric, log, cảnh báo), **cấu hình** cả server lẫn client sao cho lỗi được cô lập, **bảo mật** (mạng, xác thực, phân quyền, mã hoá), **dung lượng** (ước lượng, mở rộng), và **quy trình** (điều tra sự cố, nâng cấp, thay đổi cấu hình).

Phép so sánh: Redis là **động cơ** rất nhanh và ít hỏng; vận hành là **bảng đồng hồ, hệ thống phanh và lịch bảo dưỡng**. Động cơ tốt không cứu được chiếc xe không có đồng hồ báo nhiệt độ.

### 1.3 Dùng để làm gì

- Phát hiện vấn đề trước người dùng: bộ nhớ sắp đầy, replica mất kết nối, độ trễ tăng.
- Rút ngắn thời gian điều tra khi có timeout: biết hỏi câu nào, chạy lệnh nào, theo thứ tự nào.
- Ngăn lỗi nhỏ lan rộng: timeout ngắn, giới hạn hàng đợi, backoff có jitter.
- Ngăn truy cập trái phép và giới hạn thiệt hại khi bị lộ mật khẩu.
- Lên kế hoạch dung lượng và nâng cấp không gián đoạn.

### 1.4 Vì sao cần làm kỹ (và khi nào làm nhẹ)

| Mức | Gồm | Hợp với |
|---|---|---|
| Tối thiểu | `maxmemory`, mật khẩu, mạng riêng, metric cơ bản | Dev, staging, cache không quan trọng |
| Chuẩn | Thêm ACL theo ứng dụng, cảnh báo đầy đủ, cấu hình client chống bão, runbook | Production thông thường |
| Cao | Thêm TLS, diễn tập failover định kỳ, kiểm thử tải, quy trình thay đổi có review | Dữ liệu người dùng, thanh toán, quy mô lớn |

Khi nào làm nhẹ: dịch vụ managed lo phần lớn hạ tầng (kernel, failover, vá lỗi), nhưng **phía client** (timeout, kết nối, retry) và **giám sát** vẫn là việc của bạn.

### 1.5 Bài viết này đi qua những gì

- Đường đi của một lệnh và mọi chỗ có thể chậm.
- Kết nối: bão kết nối, TCP chết im lặng, hành vi của Lettuce khi mất kết nối.
- Hệ điều hành, bảo mật, dung lượng.
- Thực hành: dashboard và cảnh báo, cấu hình Lettuce production, ACL, TLS, runbook điều tra timeout.
- Sáu sự cố và một case study.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Command timeout | Thời gian client chờ kết quả một lệnh | 500 ms |
| Connect timeout | Thời gian chờ thiết lập kết nối | 1 giây |
| `maxclients` | Số kết nối tối đa Redis chấp nhận | Mặc định 10.000 |
| Bão kết nối | Nhiều client kết nối lại cùng lúc | Sau khi Redis restart |
| Backoff có jitter | Thời gian chờ trước khi thử lại tăng dần, cộng ngẫu nhiên | 100 ms → 30 giây |
| TCP keepalive | Gói thăm dò phát hiện kết nối TCP đã chết | `tcp-keepalive 300` |
| ACL | Người dùng và quyền theo lệnh, theo key (Redis 6+) | `user app on ~cart:* +@read +@write` |
| `protected-mode` | Chặn kết nối từ ngoài khi chưa có mật khẩu | Mặc định `yes` |
| RED metric | Rate, Errors, Duration của một thành phần | Lệnh/giây, lỗi/giây, độ trễ p99 |
| Runbook | Quy trình từng bước cho một loại sự cố | "Timeout Redis hàng loạt" |

Mô hình tư duy: **mỗi lệnh đi qua bảy chặng**: hàng đợi trong client, kết nối TCP, mạng, hàng đợi trong Redis, thực thi, phản hồi qua mạng, giải mã trong client. Timeout là triệu chứng; điều tra là tìm chặng nào chậm. Phần lớn công cụ trong bài trả lời câu hỏi "chặng nào?".

## 3. Cơ chế hoạt động

Mục này đi qua các cơ chế quyết định độ ổn định của Redis trong production.

### 3.1 Bảy chặng của một lệnh và nơi sinh ra timeout

| Chặng | Có thể chậm vì | Công cụ nhìn thấy |
|---|---|---|
| 1. Hàng đợi trong client | Kết nối đang mất, lệnh xếp hàng chờ; pool cạn (Jedis) | Metric client, thread dump |
| 2. Kết nối TCP | Kết nối chết im lặng, đang reconnect | Log client, `ss -tn` |
| 3. Mạng đi | Mạng bão hoà, mất gói | Metric mạng, `--latency` từ máy ứng dụng |
| 4. Hàng đợi trong Redis | Lệnh khác đang chặn, fork, script | `SLOWLOG`, `LATENCY LATEST` |
| 5. Thực thi | Lệnh O(N), big key | `SLOWLOG`, `commandstats` |
| 6. Mạng về | Value lớn, băng thông node | `instantaneous_output_kbps` |
| 7. Client giải mã | GC pause, CPU ứng dụng bão hoà | Log GC, metric JVM |

Quy tắc phân biệt nhanh: nếu **mọi** ứng dụng dùng Redis cùng timeout cùng lúc, nghi chặng 3–6 (Redis hoặc mạng); nếu chỉ **một** service hoặc **một số pod** timeout, nghi chặng 1, 2, 7 (phía client). `redis-cli --latency` chạy từ **máy ứng dụng** phân biệt mạng với client: nếu `--latency` vẫn thấp trong lúc ứng dụng timeout, vấn đề ở trong ứng dụng.

**Hệ quả thực tế:** đo độ trễ ở cả hai phía. Metric `lettuce.command.completion` (phía client) cao trong khi `commandstats` (phía server) thấp nghĩa là thời gian bị tiêu ở chặng 1–3 hoặc 6–7.

### 3.2 Kết nối TCP chết im lặng

Khi một node bị thay thế (failover của dịch vụ managed, máy ảo chết đột ngột), kết nối TCP từ ứng dụng tới node cũ có thể **không nhận được gói đóng kết nối** nào. Phía client, socket vẫn "mở":

1. Client gửi lệnh vào socket; hệ điều hành gửi gói, không nhận được ACK, bắt đầu gửi lại (retransmit) với khoảng cách tăng dần.
2. Command timeout (500 ms) báo lỗi cho lệnh, nhưng **kết nối không bị đóng**: Lettuce chỉ huỷ lệnh, vẫn giữ kết nối và gửi lệnh tiếp theo vào cùng socket.
3. Trên Linux, kết nối chỉ bị hệ điều hành coi là chết sau khi hết số lần retransmit theo `net.ipv4.tcp_retries2` (mặc định 15), có thể kéo dài khoảng 15 phút.
4. Trong suốt khoảng đó, mọi lệnh trên kết nối này đều timeout, dù node mới đã sẵn sàng.

Sơ đồ dưới cho thấy chuỗi đó và cách TCP keepalive hoặc `TCP_USER_TIMEOUT` rút ngắn nó:

```flow
title: Failover: kết nối tới node cũ chết im lặng, lệnh timeout tới khi TCP bỏ cuộc
actors: Ứng dụng (Lettuce), Kernel (TCP), Node Redis cũ, Node Redis mới
Ứng dụng (Lettuce) -> Node Redis cũ: GET session:abc qua kết nối có sẵn | Node cũ vừa biến mất, không gửi gói đóng kết nối.
Kernel (TCP) -> Kernel (TCP): không có ACK, retransmit với khoảng cách tăng dần
Ứng dụng (Lettuce) -x Node Redis cũ: command timeout 500 ms | Lệnh lỗi nhưng kết nối vẫn được giữ.
Ứng dụng (Lettuce) -> Node Redis cũ: lệnh tiếp theo vào cùng socket | Tiếp tục timeout.
note Node Redis mới: Node mới đã sẵn sàng từ lâu, DNS đã trỏ sang
Kernel (TCP) -> Ứng dụng (Lettuce): hết tcp_retries2 (khoảng 15 phút): đóng kết nối | Lettuce mới reconnect.
Ứng dụng (Lettuce) -> Node Redis mới: kết nối mới, AUTH, lệnh thành công
note: Keepalive dày hoặc TCP_USER_TIMEOUT vài giây giúp phát hiện kết nối chết trong chừng 10–30 giây
```

**Hệ quả thực tế:** cấu hình TCP keepalive với chu kỳ ngắn, hoặc `TCP_USER_TIMEOUT`, ở phía client là bắt buộc trên môi trường có failover (đặc biệt dịch vụ managed dùng DNS endpoint). Mục 4.2 có cấu hình cụ thể.

### 3.3 Hành vi của Lettuce khi mất kết nối

Mặc định, khi kết nối mất, Lettuce:

1. Tự kết nối lại (`autoReconnect` mặc định bật) với khoảng chờ tăng dần (backoff luỹ thừa, tối đa khoảng 30 giây).
2. **Nhận và giữ lệnh mới trong hàng đợi** trong lúc chờ kết nối lại (`DisconnectedBehavior.DEFAULT` khi bật auto-reconnect), thay vì từ chối ngay. Hàng đợi mặc định không giới hạn (`requestQueueSize` = `Integer.MAX_VALUE`).
3. Mỗi lệnh trong hàng đợi vẫn chịu command timeout; nhưng nếu ứng dụng gửi lệnh bất đồng bộ không chờ (fire-and-forget) hoặc timeout dài, hàng đợi phình to, bộ nhớ JVM tăng.
4. Khi kết nối lại, Lettuce gửi lại các lệnh đang chờ. Lệnh không idempotent có thể đã chạy một lần trên server trước khi mất kết nối, rồi chạy lần nữa.

Lựa chọn an toàn hơn cho production: `DisconnectedBehavior.REJECT_COMMANDS` (từ chối ngay khi mất kết nối, ứng dụng đi đường lui) cùng `requestQueueSize` có giới hạn.

**Hệ quả thực tế:** hiểu hàng đợi lệnh của client như một thành phần có thể đầy; giới hạn nó, và chọn rõ giữa "chờ kết nối lại" và "từ chối ngay" theo loại dữ liệu.

### 3.4 Bão kết nối

Khi Redis khởi động lại hoặc failover, mọi client mất kết nối cùng lúc và kết nối lại gần như cùng lúc:

1. Hàng trăm pod × số kết nối mỗi pod (Lettuce: thường vài kết nối; Jedis: kích thước pool) gửi `SYN` trong một khoảnh khắc.
2. Hàng đợi chấp nhận kết nối của hệ điều hành (`tcp-backlog` của Redis, mặc định 511, bị giới hạn bởi `net.core.somaxconn`) tràn: một phần `SYN` bị bỏ, client phải chờ gửi lại.
3. Mỗi kết nối thành công còn tốn `AUTH`, `HELLO`, `CLIENT SETNAME`, TLS handshake nếu có: CPU Redis tăng vọt cho việc không phải lệnh dữ liệu.
4. Nếu số kết nối vượt `maxclients` (mặc định 10.000), Redis trả `ERR max number of clients reached`; client thử lại ngay, tạo thêm tải.

Sơ đồ dưới so sánh thử lại không có và có jitter:

```flow
title: Bão kết nối sau khi Redis khởi động lại, và backoff có jitter
actors: 300 pod ứng dụng, Redis, Kernel (backlog)
300 pod ứng dụng -> Kernel (backlog): 300 × 8 kết nối gửi SYN trong cùng 50 ms | Redis vừa lên lại.
Kernel (backlog) -x 300 pod ứng dụng: backlog 511 đầy, bỏ SYN | Client chờ rồi gửi lại.
300 pod ứng dụng -> Redis: kết nối được: AUTH, HELLO, TLS handshake | CPU Redis 100% cho việc bắt tay.
Redis -x 300 pod ứng dụng: ERR max number of clients reached (một phần) | Pod rò rỉ kết nối làm tổng vượt maxclients.
300 pod ứng dụng -> Redis: thử lại ngay, cùng lúc | Lặp lại vòng bão.
note: Backoff luỹ thừa có jitter: mỗi pod chờ một khoảng ngẫu nhiên khác nhau
300 pod ứng dụng -> Redis: kết nối rải đều trong vài giây | Backlog và CPU không bị dồn.
Redis --> 300 pod ứng dụng: mọi kết nối thành công sau khoảng 5 giây
```

**Hệ quả thực tế:** giới hạn số kết nối mỗi pod, dùng backoff có jitter, đặt `somaxconn` đủ lớn, theo dõi `connected_clients` và `rejected_connections`, và đặt `maxclients` theo tính toán (số pod tối đa khi autoscale × kết nối mỗi pod × hệ số dự phòng).

### 3.5 Hệ điều hành và môi trường chạy

Các thiết lập Redis tự cảnh báo khi khởi động, và các thiết lập không cảnh báo nhưng quan trọng:

1. `vm.overcommit_memory = 1` và tắt Transparent Huge Pages: để fork không thất bại và không gây trễ (bài 2.4).
2. `net.core.somaxconn` ≥ `tcp-backlog`: Redis cảnh báo nếu nhỏ hơn.
3. **Swap:** bộ nhớ Redis bị swap làm truy cập RAM thành truy cập đĩa; `mem_fragmentation_ratio` nhỏ hơn 1 là dấu hiệu. Hoặc tắt swap, hoặc đặt `vm.swappiness` thấp, và giữ RSS dưới RAM vật lý.
4. **Giới hạn file descriptor:** `maxclients` cần `ulimit -n` lớn hơn (`maxclients` + khoảng 32); nếu không, Redis tự giảm `maxclients` và ghi log.
5. **CPU:** luồng chính nên có nhân riêng; máy ảo loại "burstable" có thể bị giới hạn CPU khi hết credit, gây trễ không giải thích được.
6. **Container:** giới hạn bộ nhớ của container phải lớn hơn `maxmemory` cộng phần fork và phân mảnh (bài 2.4); `vm.overcommit_memory` là thiết lập của node.

**Hệ quả thực tế:** đưa các thiết lập này vào image máy chủ hoặc cấu hình node pool, kiểm tra bằng log khởi động của Redis (không còn dòng `WARNING`).

### 3.6 Mô hình bảo mật của Redis

Redis được thiết kế để chạy trong mạng tin cậy. Các lớp bảo vệ, từ ngoài vào trong:

1. **Mạng:** chỉ mở cho subnet ứng dụng (security group, network policy); không bao giờ có IP công khai. `bind` chỉ địa chỉ nội bộ.
2. **`protected-mode yes`** (mặc định từ 3.2): khi không đặt mật khẩu và `bind` mọi địa chỉ, Redis chỉ nhận kết nối từ localhost. Đây là lưới an toàn cuối cùng, không phải cơ chế bảo mật chính.
3. **Xác thực và ACL (Redis 6+):** mỗi ứng dụng một user, chỉ có quyền với tiền tố key của mình và nhóm lệnh cần thiết; tắt user `default` hoặc đặt mật khẩu mạnh cho nó. `ACL LOG` ghi lại các lần bị từ chối.
4. **Lệnh nguy hiểm:** Redis 7.0 thêm `enable-protected-configs`, `enable-debug-command`, `enable-module-command` (mặc định `no`): chặn `CONFIG SET` các tham số như `dir`, `dbfilename`, chặn `DEBUG` và `MODULE LOAD` từ client. Trước 7.0, kẻ có quyền chạy lệnh có thể dùng `CONFIG SET dir` và `dbfilename` để ghi file tuỳ ý lên đĩa (kỹ thuật chiếm máy chủ đã được biết rộng rãi), hoặc `REPLICAOF` tới một server độc hại để nạp module.
5. **TLS (Redis 6+):** mã hoá giữa client và server, giữa master và replica, trong cluster bus. Cần khi mạng không hoàn toàn tin cậy hoặc theo yêu cầu tuân thủ.
6. **Vá lỗi:** Redis có các lỗ hổng nghiêm trọng liên quan tới bộ thông dịch Lua; ví dụ tháng 10/2025 công bố CVE-2025-49844, cho phép người dùng đã xác thực chạy mã trên máy chủ qua script Lua. Theo dõi thông báo bảo mật và nâng cấp bản vá; hạn chế quyền `EVAL`/`FUNCTION` bằng ACL cho user không cần chúng.

**Hệ quả thực tế:** mật khẩu chung cho mọi ứng dụng cộng quyền `+@all` nghĩa là một ứng dụng bị lộ mật khẩu thì mọi dữ liệu và cả máy chủ đều có nguy cơ; ACL theo ứng dụng giới hạn thiệt hại.

### 3.7 Ước lượng dung lượng

Bốn tài nguyên, mỗi cái có công thức thô:

1. **Bộ nhớ:** dữ liệu đo được (bài 3.3) × (1 + tăng trưởng dự kiến 12 tháng); RAM máy ≥ `maxmemory` × 1,3–2 tuỳ persistence và mức ghi (phân mảnh, copy-on-write khi fork, buffer).
2. **CPU luồng chính:** lệnh mỗi giây giờ cao điểm × hệ số dự phòng; giữ dưới khoảng 50–60% CPU luồng chính ở cao điểm để chịu đột biến. Vượt thì giảm lệnh tốn kém, pipeline, replica cho đọc, hoặc thêm shard.
3. **Mạng:** byte mỗi giây ra = lệnh đọc mỗi giây × kích thước value trung bình; so với băng thông loại máy, giữ dưới khoảng 50%.
4. **Kết nối:** số pod tối đa (sau autoscale) × kết nối mỗi pod × 1,5, nhỏ hơn `maxclients`.

**Hệ quả thực tế:** tài nguyên nào chạm ngưỡng trước quyết định hướng mở rộng: bộ nhớ hay CPU ghi thì Cluster; CPU đọc thì replica; mạng thì giảm kích thước value và cache cục bộ.

## 4. Sử dụng trong thực tế

Mục này trình bày cấu hình, dashboard và quy trình ShopNow dùng cho Redis production.

### 4.1 Dashboard và cảnh báo

ShopNow dùng `redis_exporter` (một exporter mã nguồn mở cho Prometheus) chạy cạnh mỗi node, với user ACL chỉ đọc thông tin. Luật cảnh báo chính:

```yaml
groups:
- name: redis
  rules:
  - alert: RedisDown
    expr: redis_up == 0
    for: 1m
  - alert: RedisMemoryHigh
    expr: redis_memory_used_bytes / redis_memory_max_bytes > 0.85
    for: 10m
  - alert: RedisEvictingNonCache
    expr: rate(redis_evicted_keys_total{role!="cache"}[5m]) > 0
  - alert: RedisRejectedConnections
    expr: increase(redis_rejected_connections_total[5m]) > 0
  - alert: RedisReplicaMissing
    expr: redis_connected_slaves < 1
    for: 2m
  - alert: RedisRdbFailing
    expr: redis_rdb_last_bgsave_status == 0
  - alert: RedisHitRatioLow
    expr: rate(redis_keyspace_hits_total{role="cache"}[10m]) /
          (rate(redis_keyspace_hits_total{role="cache"}[10m]) + rate(redis_keyspace_misses_total{role="cache"}[10m])) < 0.8
    for: 30m
```

Dashboard chia bốn hàng: **sức khoẻ** (up, role, uptime, replica), **tải** (lệnh/giây theo loại lệnh, CPU luồng chính, mạng vào ra), **bộ nhớ** (used, RSS, maxmemory, phân mảnh, evicted, expired), **kết nối** (connected, blocked, rejected). Thêm một hàng từ **phía client**: độ trễ p99 của `lettuce.command.completion` theo service và theo lệnh, số lỗi timeout. Nhãn `role` (cache, session, cart) được gắn ở cấu hình scrape để luật cảnh báo phân biệt instance.

### 4.2 Cấu hình Lettuce cho production

Spring Boot cho phép tuỳ biến `ClientResources` và `ClientOptions`. Cấu hình ShopNow cho `redis-session` (một node có Sentinel; với cluster dùng `ClusterClientOptions` và giữ cấu hình làm mới topology ở bài 3.2):

```java
@Configuration
public class LettuceProductionConfig {

    @Bean
    ClientResourcesBuilderCustomizer reconnectWithJitter() {
        return builder -> builder.reconnectDelay(Delay.fullJitter());   // backoff luỹ thừa có jitter
    }

    @Bean
    LettuceClientConfigurationBuilderCustomizer productionClientOptions() {
        SocketOptions socket = SocketOptions.builder()
            .connectTimeout(Duration.ofSeconds(1))
            .keepAlive(SocketOptions.KeepAliveOptions.builder()
                .enable()
                .idle(Duration.ofSeconds(15))        // bắt đầu thăm dò sau 15 giây im lặng
                .interval(Duration.ofSeconds(5))
                .count(3))                           // 3 lần không trả lời: kết nối chết
            .build();
        ClientOptions options = ClientOptions.builder()
            .socketOptions(socket)
            .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
            .requestQueueSize(10_000)
            .timeoutOptions(TimeoutOptions.enabled(Duration.ofMillis(500)))
            .build();
        return builder -> builder.clientOptions(options);
    }
}
```

Giải thích từng quyết định:

- `Delay.fullJitter()`: mỗi pod chờ một khoảng ngẫu nhiên giữa 0 và giới hạn tăng dần, phá vỡ bão kết nối.
- Keepalive 15 + 5 × 3 giây: kết nối chết im lặng được phát hiện sau khoảng 30 giây thay vì 15 phút. Các tuỳ chọn `idle`, `interval`, `count` cần transport native của Netty (epoll trên Linux, thêm phụ thuộc `netty-transport-native-epoll`); không có, chỉ bật được keepalive với thời gian mặc định của hệ điều hành (thường 2 giờ). Các bản Lettuce 6.x mới hơn còn có tuỳ chọn `TCP_USER_TIMEOUT` để giới hạn thời gian chờ ACK của dữ liệu đã gửi.
- `REJECT_COMMANDS` và hàng đợi 10.000: Redis mất kết nối thì lệnh lỗi ngay, cache đi đường lui tới database, session trả lỗi rõ ràng; không có hàng đợi phình vô hạn trong JVM.
- `TimeoutOptions` 500 ms áp dụng cho cả API bất đồng bộ và reactive, không chỉ API đồng bộ.

Kiểm chứng: trên staging, chặn mạng tới Redis bằng `iptables -A OUTPUT -p tcp --dport 6379 -j DROP` (giả lập chết im lặng) trong 60 giây, đo thời gian tới khi Lettuce reconnect sau khi gỡ luật, so sánh có và không có keepalive.

### 4.3 ACL theo ứng dụng

File ACL (`aclfile /etc/redis/users.acl` trong `redis.conf`) cho `redis-cart`:

```text
user default off
user cart-service on #<sha256-mật-khẩu> ~cart:* ~checkout:* ~dq:* &* -@all +@read +@write +@hash +@sortedset +@list +@string +@keyspace +@scripting -@dangerous +ping +info
user ops-readonly on #<sha256> ~* -@all +@read +info +slowlog|get +latency|latest +client|list +memory|usage +config|get
user exporter on #<sha256> -@all +info +ping +config|get +slowlog|get +latency|latest +client|list
user replication on #<sha256> -@all +psync +replconf +ping
```

Quyết định: tắt `default` để mọi kết nối phải chỉ rõ user; `cart-service` chỉ chạm key `cart:*`, `checkout:*`, `dq:*`, có `@scripting` vì dùng Lua nhưng không có `@dangerous`; user vận hành chỉ đọc; exporter chỉ có lệnh thông tin; replica xác thực bằng user riêng (`masteruser replication` và `masterauth` trên replica). Kiểm tra bằng `ACL DRYRUN cart-service FLUSHALL` (7.0+) trong CI và theo dõi `ACL LOG`: mỗi dòng là một lần bị từ chối, có thể là lỗi cấu hình hoặc dấu hiệu tấn công.

Spring Boot dùng `spring.data.redis.username` và `password` cho user ACL. Mật khẩu lấy từ trình quản lý secret, xoay vòng bằng cách thêm mật khẩu mới cho user (`ACL SETUSER cart-service >mật-khẩu-mới`, user có thể có nhiều mật khẩu), deploy ứng dụng, rồi xoá mật khẩu cũ (`<mật-khẩu-cũ`).

### 4.4 TLS

Cấu hình server (Redis 6+ biên dịch với TLS, có sẵn trong image chính thức):

```text
port 0                              # tắt cổng không mã hoá
tls-port 6379
tls-cert-file /etc/redis/tls/redis.crt
tls-key-file /etc/redis/tls/redis.key
tls-ca-cert-file /etc/redis/tls/ca.crt
tls-auth-clients optional           # không bắt buộc client cert; dùng ACL để xác thực
tls-replication yes
tls-cluster yes                     # nếu là cluster
```

Phía Spring Boot 3.1+, dùng SSL bundle:

```yaml
spring:
  ssl:
    bundle:
      pem:
        redis:
          truststore:
            certificate: file:/etc/shopnow/tls/redis-ca.crt
  data:
    redis:
      ssl:
        enabled: true
        bundle: redis
```

TLS tốn thêm CPU cho handshake và mã hoá: handshake làm bão kết nối nặng hơn (mục 3.4), nên càng cần jitter và kết nối lâu dài. Đo lại thông lượng sau khi bật; I/O threads (bài 2.1) giúp phần mã hoá. Theo dõi hạn chứng chỉ bằng cảnh báo trước 30 ngày.

### 4.5 Runbook: timeout Redis hàng loạt

Quy trình ShopNow, theo thứ tự, dừng ở bước tìm thấy nguyên nhân:

1. **Phạm vi:** mọi service hay một service? Mọi pod hay một số pod? (Dashboard độ trễ phía client theo service, theo pod.) Một số pod → nhảy tới bước 6.
2. **Redis còn sống và phản hồi?** `redis-cli -h <host> --latency` từ một pod ứng dụng trong 30 giây. Độ trễ thấp → vấn đề ở client (bước 6).
3. **Lệnh chặn?** `SLOWLOG GET 20`, `LATENCY LATEST`. Có lệnh hàng trăm ms trở lên → xác định client (cột địa chỉ, tên client), dừng nguồn.
4. **Fork, persistence, bộ nhớ?** `INFO persistence` (`rdb_bgsave_in_progress`, `aof_rewrite_in_progress`), `INFO stats` (`latest_fork_usec`), `INFO memory` (phân mảnh < 1 là swap).
5. **CPU, mạng, kết nối?** CPU luồng chính, `instantaneous_output_kbps`, `connected_clients`, `rejected_connections`, `blocked_clients`. Mạng bão hoà → hot key lớn (bài 4.1).
6. **Phía client:** log reconnect, số lệnh trong hàng đợi, thread dump (thread chờ Redis), GC pause, CPU pod. Một số pod timeout sau failover → kết nối chết im lặng (mục 3.2): khởi động lại các pod đó và kiểm tra cấu hình keepalive.
7. **Hạ tầng:** sự kiện của nhà cung cấp cloud (bảo trì, failover), thay đổi mạng gần đây, máy ảo burstable hết credit.

Trong lúc điều tra, ưu tiên **giảm tác động**: tắt tính năng gây tải (cờ tính năng), tăng TTL cache cục bộ, chuyển đọc sang replica; ghi lại thời điểm và lệnh đã chạy cho post-mortem.

### 4.6 Thay đổi cấu hình và nâng cấp

- Thay đổi qua `CONFIG SET` chỉ sống tới lần khởi động lại; quy trình ShopNow: thay đổi file cấu hình trong Git, review, triển khai bằng công cụ cấu hình, rồi `CONFIG SET` (hoặc khởi động lại có kế hoạch). `CONFIG REWRITE` ghi cấu hình đang chạy vào file nhưng làm lệch khỏi Git nếu dùng tuỳ tiện.
- Nâng cấp phiên bản: replica trước, failover có chủ đích, rồi master cũ (bài 3.1); đọc ghi chú phát hành về thay đổi mặc định (ví dụ các tham số lazyfree, I/O threads) và lệnh bị đổi tên hoặc loại bỏ.
- Mọi thay đổi có kế hoạch quay lui và được thực hiện ngoài giờ cao điểm, có người theo dõi dashboard.

### 4.7 Dịch vụ managed

Với ElastiCache, MemoryDB hay dịch vụ tương tự, phần việc chuyển giao gồm phần cứng, kernel, vá lỗi, failover, sao lưu. Phần **vẫn là của bạn**:

- Cấu hình client: timeout, keepalive, jitter, xử lý DNS endpoint (JVM cache DNS: đặt `networkaddress.cache.ttl` vài giây nếu dùng endpoint DNS đổi IP khi failover).
- Tham số Redis qua parameter group: `maxmemory-policy`, `notify-keyspace-events`, `slowlog-*`, `latency-monitor-threshold`.
- Giám sát: metric của nhà cung cấp (CPU luồng chính thường có metric riêng, ví dụ `EngineCPUUtilization` trên ElastiCache) cộng metric phía client.
- Dung lượng và loại node; chi phí truyền dữ liệu giữa các vùng.
- Diễn tập failover (dịch vụ thường có API kích hoạt failover thử).

### 4.8 Ví dụ ước lượng dung lượng cho `redis-session`

Đội ShopNow chuẩn bị cho mùa mua sắm cuối năm, áp dụng công thức ở mục 3.7 với số liệu đo trên production (số liệu minh hoạ):

| Tài nguyên | Hiện tại | Dự kiến cao điểm | Giới hạn an toàn | Kết luận |
|---|---|---|---|---|
| Bộ nhớ | 3,1 GB (2,4 triệu session × khoảng 1,3 KB) | 7 GB (gấp 2,2 lần) | `maxmemory` 10 GB, máy 16 GB | Đủ, nâng `maxmemory` từ 6 lên 10 GB |
| Lệnh/giây | 45.000 | 110.000 | Khoảng 60% CPU luồng chính ≈ 120.000 | Sát ngưỡng: bật đọc từ replica cho kiểm tra session chỉ đọc |
| Mạng ra | 60 MB/s | 150 MB/s | 50% của 10 Gbps ≈ 600 MB/s | Đủ |
| Kết nối | 120 pod × 4 = 480 | 400 pod × 4 = 1.600 | `maxclients` 10.000 | Đủ |

Cách lấy từng con số: bộ nhớ mỗi session từ `MEMORY USAGE` lấy mẫu 1.000 session; lệnh mỗi giây từ `instantaneous_ops_per_sec` giờ cao điểm năm trước nhân hệ số tăng trưởng; CPU tương ứng từ đo trên staging bằng `redis-benchmark` với tỉ lệ lệnh giống production (đọc hash, ghi hash, `EXPIRE`). Tài nguyên chạm ngưỡng trước là CPU, nên hướng mở rộng là chia tải đọc, không phải máy nhiều RAM hơn. Bảng này được lưu trong tài liệu vận hành và cập nhật mỗi quý.

### 4.9 Diễn tập sự cố

Cấu hình đúng trên giấy chỉ được chứng minh khi sự cố thật xảy ra; ShopNow tạo sự cố có kiểm soát trên staging mỗi tháng, mỗi lần một kịch bản, đo thời gian phục hồi và tỉ lệ lỗi phía người dùng:

| Kịch bản | Cách tạo | Kỳ vọng |
|---|---|---|
| Redis khởi động lại | `docker restart` hoặc failover có chủ đích | Kết nối lại trong 10 giây, không có `rejected_connections` |
| Kết nối chết im lặng | `iptables -j DROP` cổng 6379 trên một pod trong 60 giây | Pod phát hiện trong khoảng 30 giây nhờ keepalive, reconnect khi mạng trở lại |
| Redis chậm | `DEBUG SLEEP 2` (chỉ staging) hoặc chèn độ trễ mạng bằng `tc qdisc ... netem delay 300ms` | Cache đi đường lui, API chậm thêm tối đa 500 ms, không treo thread |
| Bộ nhớ đầy | Hạ `maxmemory` tạm thời | Cache evict; giỏ hàng trả 503 có thông báo, cảnh báo kích hoạt |
| Mất một shard cluster | Dừng master và replica của một shard | Với `cluster-require-full-coverage no`, chỉ phần key của shard đó lỗi |

Mỗi lần diễn tập kết thúc bằng một ghi chú ngắn: kỳ vọng nào sai, sửa gì. Lần diễn tập "kết nối chết im lặng" đầu tiên phát hiện image ứng dụng thiếu thư viện epoll nên tuỳ chọn keepalive chi tiết không có tác dụng; lỗi này sẽ không ai thấy cho tới sự cố thật.

## 5. Bẫy thường gặp và sự cố

### 5.1 Bão kết nối sau khi Redis khởi động lại

- **Triệu chứng:** Redis đã lên lại nhưng trong vài phút ứng dụng vẫn lỗi; log Redis có `max number of clients reached`; `rejected_connections` tăng.
- **Nguyên nhân:** hàng trăm pod kết nối lại cùng lúc, không có jitter; pool Jedis lớn mỗi pod.
- **Phát hiện:** biểu đồ `connected_clients` dựng đứng; log reconnect phía client dồn trong cùng một giây.
- **Khắc phục:** tạm thời giảm số pod hoặc tăng `maxclients`; khởi động lại pod theo đợt.
- **Phòng ngừa:** backoff có jitter, giới hạn kết nối mỗi pod, tính `maxclients` theo số pod tối đa.

### 5.2 Một nửa số pod timeout 15 phút sau failover

- **Triệu chứng:** sau failover của dịch vụ managed, một phần pod timeout liên tục khoảng 15 phút rồi tự hết; pod khởi động lại thì hết ngay.
- **Nguyên nhân:** kết nối TCP tới node cũ chết im lặng; client chỉ nhận ra khi hệ điều hành bỏ cuộc retransmit.
- **Phát hiện:** `ss -tn` trong pod thấy kết nối tới IP node cũ còn ở trạng thái `ESTAB` với hàng đợi gửi khác 0; metric timeout theo pod.
- **Khắc phục:** khởi động lại các pod bị ảnh hưởng.
- **Phòng ngừa:** TCP keepalive ngắn hoặc `TCP_USER_TIMEOUT` (mục 4.2), làm mới topology định kỳ, diễn tập failover và đo.

### 5.3 JVM hết bộ nhớ vì hàng đợi lệnh khi Redis mất kết nối

- **Triệu chứng:** Redis không truy cập được 3 phút; trong lúc đó service ghi sự kiện phân tích (fire-and-forget bất đồng bộ) bị `OutOfMemoryError`.
- **Nguyên nhân:** Lettuce giữ lệnh trong hàng đợi không giới hạn khi mất kết nối; service gửi hàng chục nghìn lệnh mỗi giây không chờ kết quả.
- **Phát hiện:** heap dump thấy hàng triệu đối tượng lệnh của Lettuce.
- **Khắc phục:** khởi động lại service.
- **Phòng ngừa:** `REJECT_COMMANDS`, `requestQueueSize` có giới hạn; dữ liệu phân tích không được mất thì đưa vào Kafka thay vì Redis.

### 5.4 Redis lộ ra Internet bị chiếm quyền

- **Triệu chứng:** dữ liệu bị xoá, xuất hiện key lạ hoặc thông điệp đòi tiền chuộc; CPU máy chủ cao do tiến trình lạ.
- **Nguyên nhân:** Redis có IP công khai, `protected-mode no`, mật khẩu yếu hoặc không có; công cụ quét tự động tìm thấy.
- **Phát hiện:** `CLIENT LIST` thấy IP lạ; `ACL LOG`; `CONFIG GET dir` lạ (bản trước 7.0).
- **Khắc phục:** cô lập máy, coi là đã bị xâm nhập, dựng lại từ đầu, xoay vòng mọi bí mật có thể đã lộ.
- **Phòng ngừa:** không IP công khai, ACL, Redis 7.0+ với các `enable-*` mặc định, quét cấu hình hạ tầng tự động tìm cổng 6379 mở ra ngoài.

### 5.5 `maxclients` chạm trần do rò rỉ kết nối

- **Triệu chứng:** số kết nối tăng dần qua nhiều ngày tới khi chạm 10.000; kết nối mới bị từ chối.
- **Nguyên nhân:** một service dùng Jedis không trả kết nối về pool (thiếu try-with-resources), pool tạo kết nối mới liên tục; hoặc job tạo client mới mỗi lần chạy mà không đóng.
- **Phát hiện:** `CLIENT LIST` nhóm theo `name` hoặc địa chỉ, thấy một service có hàng nghìn kết nối `idle` rất lâu.
- **Khắc phục:** `CLIENT KILL` theo địa chỉ, sửa code.
- **Phòng ngừa:** đặt `CLIENT SETNAME` cho mọi ứng dụng (`spring.data.redis.client-name`), cảnh báo `connected_clients` theo xu hướng; `timeout` server (đóng kết nối nhàn rỗi quá lâu) cho instance có client không tin cậy.

### 5.6 Swap làm độ trễ tăng gấp trăm lần

- **Triệu chứng:** độ trễ p99 từ 1 ms lên 100 ms, không có lệnh chậm, CPU thấp.
- **Nguyên nhân:** RSS vượt RAM khả dụng (phân mảnh, process khác cùng máy), hệ điều hành đẩy trang của Redis ra swap.
- **Phát hiện:** `mem_fragmentation_ratio` < 1; `vmstat` thấy `si`/`so` khác 0; `/proc/<pid>/status` (`VmSwap`).
- **Khắc phục:** giải phóng bộ nhớ trên máy, failover sang replica khoẻ.
- **Phòng ngừa:** máy chỉ chạy Redis, RAM đủ dư, `vm.swappiness` thấp, cảnh báo RSS so với RAM.

## 6. Trade-off, so sánh và khi nào không dùng

| Tiêu chí | Tự vận hành | Managed |
|---|---|---|
| Kiểm soát cấu hình, phiên bản, kernel | Toàn quyền | Giới hạn trong parameter group |
| Failover, vá lỗi, sao lưu | Tự làm | Có sẵn |
| Chi phí | Hạ tầng rẻ hơn, tốn người | Đắt hơn mỗi GB, ít người hơn |
| Sự cố phía client | Như nhau | Như nhau (DNS endpoint thêm một loại) |
| Lựa chọn Redis/Valkey | Tự do | Theo nhà cung cấp |

| Lựa chọn client khi mất kết nối | Hợp với | Rủi ro |
|---|---|---|
| Chờ kết nối lại (mặc định) | Lệnh phải chạy, ứng dụng chờ được | Hàng đợi phình, lệnh chạy lại hai lần |
| Từ chối ngay | Cache, dữ liệu có đường lui | Lỗi hiện ra ngay với người dùng nếu không có đường lui |

## 7. Vận hành production

**Checklist cấu hình mỗi instance:** `maxmemory` và policy theo loại dữ liệu; persistence theo bài 2.4; ACL theo ứng dụng, `default` tắt; không IP công khai; `maxclients` theo tính toán; `slowlog-log-slower-than` 5–10 ms, `latency-monitor-threshold` 50–100 ms; lazyfree bật; kernel đã cấu hình (không còn cảnh báo khi khởi động); exporter và luật cảnh báo; tên client cho mọi ứng dụng; runbook được liên kết từ cảnh báo.

**Checklist client:** command timeout và connect timeout; keepalive ngắn; backoff có jitter; hàng đợi khi mất kết nối có giới hạn; `CacheErrorHandler` hoặc đường lui; metric độ trễ phía client; diễn tập failover.

**Case study: 15 phút timeout sau failover (tình huống minh hoạ, dựa trên một vấn đề đã được ghi nhận rộng rãi với client Redis trên môi trường cloud).**

*Bối cảnh:* `redis-session` chạy trên dịch vụ managed, một primary và một replica, ứng dụng kết nối qua DNS endpoint. 120 pod Spring Boot với Lettuce cấu hình mặc định ngoài command timeout 500 ms.

*Dòng thời gian:*

- 02:10: nhà cung cấp bảo trì phần cứng, failover tự động sang replica trong 20 giây. DNS endpoint trỏ sang node mới.
- 02:11: khoảng 55 pod trở lại bình thường (kết nối của chúng nhận được gói reset và reconnect). 65 pod tiếp tục timeout mọi lệnh session; người dùng của các pod đó bị đẩy về trang đăng nhập.
- 02:14: cảnh báo tỉ lệ lỗi đăng nhập; kỹ sư trực kiểm tra Redis: node mới khoẻ, `--latency` từ một pod lỗi chỉ 0,4 ms. Kết luận vấn đề ở client.
- 02:20: thread dump và `ss -tn` trên pod lỗi: kết nối tới IP cũ còn `ESTAB`, hàng đợi gửi đầy.
- 02:22: khởi động lại theo đợt 65 pod; 02:26 hết lỗi. Một số pod chưa kịp khởi động lại tự hồi phục khoảng 02:25 khi hệ điều hành bỏ cuộc retransmit.

*Nguyên nhân gốc:* kết nối TCP tới node cũ chết im lặng; Lettuce giữ kết nối vì command timeout không đóng kết nối; không có keepalive ngắn nên hệ điều hành mất khoảng 15 phút để phát hiện.

*Hành động:* bật keepalive 15/5/3 với transport epoll; thêm kiểm tra định kỳ: nếu một kết nối có N timeout liên tiếp thì chủ động đóng và mở lại; diễn tập failover hằng quý có đo thời gian phục hồi từng pod; thêm vào runbook bước `ss -tn` khi chỉ một phần pod lỗi.

## 8. Góc phỏng vấn

:::interview "Cần giám sát metric nào của Redis? Đặt cảnh báo ra sao?"
Sức khoẻ: up, role, replica kết nối, trạng thái RDB/AOF. Tải: lệnh mỗi giây theo loại, CPU luồng chính, mạng vào ra theo node. Bộ nhớ: used so với maxmemory, RSS, phân mảnh, evicted và expired. Kết nối: connected, rejected, blocked. Cache: hit ratio. Độ trễ: phía server (`SLOWLOG`, latency monitor) và quan trọng hơn là phía client (p99 theo lệnh, số timeout). Cảnh báo theo ý nghĩa: bộ nhớ trên 85%, eviction trên instance không phải cache, bất kỳ kết nối bị từ chối, thiếu replica, RDB lỗi, hit ratio thấp kéo dài; phân biệt instance bằng nhãn vai trò.
:::

:::interview "Ứng dụng timeout hàng loạt khi gọi Redis: điều tra từ client tới server thế nào?"
Xác định phạm vi trước: mọi service hay một service, mọi pod hay một số pod. Chạy `redis-cli --latency` từ pod lỗi: thấp thì vấn đề ở client (kết nối chết im lặng sau failover, hàng đợi lệnh, GC, CPU pod). Cao thì xem server: `SLOWLOG` tìm lệnh chặn, `LATENCY LATEST` tìm fork hoặc expire, `INFO` cho persistence, phân mảnh dưới 1 (swap), CPU luồng chính, mạng, kết nối bị từ chối. Cuối cùng là hạ tầng: sự kiện cloud, mạng. Trong lúc điều tra, giảm tác động bằng cờ tính năng và đường lui.
:::

:::interview "Bảo mật Redis trên production: ACL, TLS, chặn lệnh nguy hiểm; chuyện gì xảy ra khi Redis lộ ra Internet?"
Redis chỉ trong mạng riêng, không IP công khai, `protected-mode` bật. ACL mỗi ứng dụng một user, giới hạn tiền tố key và nhóm lệnh, bỏ `@dangerous`, tắt user `default`; theo dõi `ACL LOG`. Redis 7.0+ mặc định chặn `CONFIG SET` các tham số như `dir`, `dbfilename`, chặn `DEBUG`, `MODULE LOAD`. TLS khi mạng không tin cậy hoặc theo tuân thủ. Vá lỗi kịp thời (đã có lỗ hổng chạy mã qua Lua). Redis lộ ra Internet bị công cụ quét tìm thấy rất nhanh; kẻ tấn công xoá dữ liệu, đòi tiền chuộc, hoặc dùng lệnh cấu hình ghi file để chiếm máy chủ và cài phần mềm độc hại.
:::

## Key takeaways

- Timeout có bảy chặng; `redis-cli --latency` từ pod lỗi tách nhanh vấn đề client với vấn đề server.
- Kết nối chết im lặng sau failover có thể kéo dài khoảng 15 phút; bật keepalive ngắn hoặc `TCP_USER_TIMEOUT`.
- Chống bão kết nối bằng backoff có jitter, giới hạn kết nối mỗi pod, tính `maxclients`; giới hạn hàng đợi lệnh của Lettuce.
- ACL theo ứng dụng, không IP công khai, Redis 7.0+ chặn cấu hình nguy hiểm; vá lỗi Lua kịp thời.
- Giám sát cả phía server lẫn phía client; mỗi cảnh báo có runbook; diễn tập failover và đo thời gian phục hồi.
