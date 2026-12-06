---
id: art-redis-java-clients
slug: redis-java-clients
title: "Client Redis cho Java: Lettuce và Jedis, kết nối, pool, pipelining và timeout"
summary: "Lettuce và Jedis khác nhau từ mô hình kết nối: kết nối dùng chung hay pool, sync, async và pipelining, lệnh chặn trên kết nối chung, timeout mặc định, pool cạn, cấu hình Spring Boot."
topic: redis
subtopic: "Nền tảng"
level: basic
readTimeMin: 26
tags: [redis, lettuce, jedis, connection-pool, pipelining, timeout]
updatedAt: 2026-12-05
relatedQuestions: [q-redis-55, q-redis-56]
relatedArticles: [spring-data-redis-basics, redis-production-operations]
---

Ứng dụng Java nói chuyện với Redis qua một thư viện client, và hai thư viện phổ biến nhất, **Lettuce** và **Jedis**, có mô hình hoàn toàn khác nhau: Lettuce cho mọi thread dùng chung **một** kết nối, Jedis cho mỗi thread mượn **một** kết nối riêng từ pool. Khác biệt đó quyết định cách bạn viết code, cách lỗi xuất hiện, và những sự cố bạn sẽ gặp: một lệnh `BLPOP` làm treo mọi lệnh khác, một instance Jedis dùng chung làm hỏng mọi lệnh, pool cạn làm request treo vô hạn. Bài này đi qua hai client từ góc nhìn của người viết ứng dụng, với số đo thật trên Lettuce 6.6 và Jedis 6.0 (bản Spring Boot 3.5.7 kéo theo), Redis 8.2.

## 1. Tổng quan: client Redis làm gì và vì sao chọn đúng quan trọng

Mục này trả lời: client Redis gồm những phần nào, Lettuce và Jedis khác nhau ở đâu, và khi nào chọn cái nào.

### 1.1 Vấn đề cần giải quyết

Các service Java của **ShopNow** dùng cả hai client và gặp những vấn đề sau:

- **Mọi lệnh Redis của một service chậm đều 5 giây.** Service dùng Lettuce trực tiếp với một `StatefulRedisConnection` chung cho cả ứng dụng, và một worker gọi `BLPOP` với timeout 5 giây trên chính kết nối đó.
- **Một service cũ dùng một instance `Jedis` làm singleton** cho cả ứng dụng; dưới tải, lỗi `JedisConnectionException` và kết quả lẫn lộn giữa các request.
- **Request treo vô hạn khi pool Jedis cạn**: pool mặc định chờ không giới hạn khi hết kết nối.
- **Redis có sự cố, service treo một phút** mỗi lệnh: timeout lệnh mặc định của Lettuce là 60 giây.
- **Ghi 10.000 key mất 4 giây** trong một job nạp dữ liệu, dù Redis rảnh.
- **Không rõ nên chọn client nào** cho service mới, và có cần pool cho Lettuce không.

### 1.2 Client Redis là gì

Client Redis là thư viện mở kết nối TCP tới Redis, mã hoá lệnh theo giao thức **RESP**, gửi đi, đọc và giải mã phản hồi. Ngoài phần đó, client quyết định:

- **Mô hình kết nối**: dùng chung hay mỗi thread một kết nối.
- **API**: đồng bộ (chặn tới khi có kết quả), bất đồng bộ (`Future`), reactive.
- **Timeout và kết nối lại** khi mạng hoặc Redis có vấn đề.
- **Hỗ trợ topology**: Sentinel, Cluster (biết slot nào ở node nào).

| | Lettuce | Jedis |
|---|---|---|
| Nền tảng | Netty, I/O không chặn | Socket chặn |
| Mô hình kết nối | **Một kết nối dùng chung** cho mọi thread (thread-safe) | **Mỗi lần mượn một kết nối** từ pool (`Jedis` không thread-safe) |
| API | Sync, async (`RedisFuture`), reactive (Reactor) | Sync; pipeline, transaction |
| Pool | Không cần cho lệnh thường; cần cho lệnh chặn, transaction dùng `WATCH` | Bắt buộc khi nhiều thread (`JedisPooled`, `JedisPool`) |
| Mặc định trong Spring Boot | Có | Phải chọn tường minh |
| Module Redis 8 (Query Engine, JSON, Bloom) | Gọi lệnh tuỳ biến | API có sẵn (`ftSearch`, `jsonSet`, `bfAdd`...) |

**Một hình ảnh để dễ nhớ.** Lettuce giống một quầy giao dịch có **một** băng chuyền hồ sơ: mọi nhân viên (thread) đặt hồ sơ (lệnh) lên cùng băng chuyền, quầy xử lý lần lượt và trả kết quả về đúng người. Rất hiệu quả, nhưng nếu ai đó đặt một hồ sơ "chờ tới khi có hàng" (`BLPOP`), cả băng chuyền đứng chờ. Jedis giống một dãy điện thoại công cộng: mỗi người cầm một máy (kết nối) trong lúc gọi rồi trả lại; hai người không thể nói chung một máy; hết máy thì phải xếp hàng chờ.

Phép so sánh đúng ở chỗ: Lettuce chia sẻ một đường truyền theo thứ tự, Jedis độc chiếm một đường truyền mỗi lần dùng. Nó thiếu một điểm: "băng chuyền" của Lettuce không đợi hồ sơ trước xong mới nhận hồ sơ sau (pipelining tự nhiên), nên một kết nối vẫn phục vụ được hàng chục nghìn lệnh mỗi giây.

**Vị trí trong hệ thống.**

```text
 Lettuce (mặc định trong Spring Boot)               Jedis
 ┌──────────────────────────────────────┐          ┌──────────────────────────────────────┐
 │ thread 1 ┐                            │          │ thread 1 ── mượn ──▶ kết nối A ──┐    │
 │ thread 2 ├─▶ một StatefulConnection ──┼─TCP─▶    │ thread 2 ── mượn ──▶ kết nối B ──┼─TCP▶│
 │ thread N ┘   (Netty, hàng đợi lệnh)   │  Redis   │ thread 3 ── chờ (pool hết) ...   │    │
 │ lệnh chặn → kết nối RIÊNG             │          │ trả kết nối khi xong (try-with-res)│   │
 └──────────────────────────────────────┘          └──────────────────────────────────────┘
```

### 1.3 Dùng để làm gì

Hiểu client giúp:

- **Không làm treo cả service** vì một lệnh chặn hay một kết nối dùng sai.
- **Đặt timeout đúng** để Redis có sự cố không kéo service chết theo.
- **Tăng thông lượng** cho job ghi nhiều bằng async hoặc pipelining.
- **Chọn client** phù hợp: Lettuce cho phần lớn service Spring; Jedis khi cần API module có sẵn hoặc mô hình đơn giản.

### 1.4 Chọn Lettuce hay Jedis

| Tình huống | Gợi ý |
|---|---|
| Service Spring Boot thông thường | Lettuce (mặc định), qua `RedisTemplate`/`StringRedisTemplate` |
| Ứng dụng reactive (WebFlux) | Lettuce reactive |
| Dùng nhiều Query Engine, JSON, Bloom của Redis 8 từ Java | Jedis (API có sẵn) hoặc Redis OM; với Lettuce phải tự định nghĩa lệnh |
| Code đơn giản, ít thread, không muốn lo Netty | Jedis với `JedisPooled` |
| Nhiều lệnh chặn (hàng đợi) | Cả hai được, nhưng lệnh chặn phải trên kết nối riêng |

**Khi nào không phải bận tâm:** service dùng Spring Data Redis với cấu hình mặc định và chỉ gọi lệnh thường; khi đó chỉ cần đặt timeout (mục 4.1). Phần còn lại của bài quan trọng khi bạn có lệnh chặn, transaction, job ghi nhiều, hoặc dùng client trực tiếp.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Redis cơ bản](redis-fundamentals), [Spring Data Redis](spring-data-redis-basics).

- **Mục 2**: thuật ngữ và mô hình tư duy "một kết nối, lệnh theo thứ tự".
- **Mục 3**: kết nối dùng chung của Lettuce, sync và async, lệnh chặn trên kết nối chung, Jedis và pool, timeout, pipelining.
- **Mục 4**: cấu hình Spring Boot với Lettuce, kết nối riêng cho lệnh chặn, Jedis với `JedisPooled`, job nạp dữ liệu bằng async, timeout và hành vi khi Redis treo, metric.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Các vấn đề vận hành sâu hơn (kết nối chết im lặng, bão kết nối, topology Cluster, keepalive) nằm ở bài [Vận hành Redis production](redis-production-operations).

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **RESP** | Giao thức văn bản đơn giản giữa client và Redis | `*2\r\n$3\r\nGET\r\n$1\r\nk\r\n` |
| **RTT** | Thời gian một vòng mạng | Khoảng 0,4 ms qua cổng Docker trên máy dev |
| **StatefulRedisConnection** | Kết nối Lettuce, thread-safe | `client.connect()` |
| **RedisFuture** | Kết quả bất đồng bộ của Lettuce | `async.set(k, v)` |
| **Pipelining** | Gửi nhiều lệnh không chờ phản hồi từng lệnh | Lettuce async, Jedis `pipelined()` |
| **Lệnh chặn** | Lệnh chờ trên server tới khi có dữ liệu | `BLPOP`, `BLMOVE`, `XREAD BLOCK` |
| **JedisPooled** | Client Jedis tự mượn và trả kết nối từ pool cho mỗi lệnh | `new JedisPooled(host, port)` |
| **JedisPool** | Pool trả về instance `Jedis` để bạn tự dùng và đóng | `pool.getResource()` |
| **Command timeout** | Thời gian tối đa chờ phản hồi một lệnh | Lettuce mặc định 60 giây |

**Mô hình tư duy: trên một kết nối, Redis trả lời theo đúng thứ tự lệnh được gửi.**

```text
 Một kết nối TCP:   lệnh 1 → lệnh 2 → lệnh 3 →            (gửi liên tục, không cần chờ)
                   ← trả lời 1 ← trả lời 2 ← trả lời 3     (theo đúng thứ tự)
 Hệ quả:
   - Lettuce dùng chung một kết nối cho mọi thread: gửi song song, nhận theo thứ tự → nhanh
   - Một lệnh chậm/chặn đứng đầu hàng → mọi trả lời sau phải chờ (head-of-line blocking)
   - Jedis: một thread độc chiếm kết nối trong lúc dùng; hai thread trên một kết nối → lẫn trả lời
```

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: kết nối dùng chung của Lettuce, sync và async, lệnh chặn, Jedis và pool, timeout, và pipelining.

### 3.1 Lettuce: một kết nối cho mọi thread

`RedisClient.connect()` trả về một `StatefulRedisConnection`, an toàn khi dùng từ nhiều thread. Lettuce đưa lệnh của mọi thread vào một hàng đợi, ghi lên socket qua Netty, và khớp phản hồi với lệnh theo thứ tự.

Đã đo trên Redis 8.2: 16 thread, mỗi thread 1.000 lệnh `INCR cnt` qua **một** kết nối: kết quả `cnt = 16000` (không mất lệnh nào), tổng thời gian 625 ms. Một kết nối phục vụ được nhiều thread vì các lệnh của các thread được gửi liên tiếp mà không chờ nhau.

Spring Boot mặc định dùng Lettuce với **một kết nối dùng chung** (`shareNativeConnection = true` trong `LettuceConnectionFactory`) cho các lệnh thường. Không cần pool cho phần lớn ứng dụng; thêm pool (`commons-pool2` và `spring.data.redis.lettuce.pool.*`) chỉ có ích khi có nhiều thao tác cần kết nối riêng (transaction `MULTI`/`WATCH`, lệnh chặn) hoặc khi một kết nối thật sự là nút cổ chai (rất hiếm).

**Hệ quả thực tế:** với Lettuce, tạo một client và một kết nối cho cả ứng dụng; không tạo kết nối mỗi request.

### 3.2 Sync, async và chi phí vòng mạng

Lettuce có ba API trên cùng một kết nối: `sync()`, `async()`, `reactive()`. API sync chặn thread gọi tới khi có phản hồi, nên mỗi lệnh tốn ít nhất một RTT.

Đã đo ghi 10.000 key `SET` từ một thread, qua cổng Docker trên máy dev (RTT khoảng 0,4 ms):

| Cách | Thời gian |
|---|---|
| `sync().set()` tuần tự | 4.415 ms |
| `async().set()` rồi chờ mọi `RedisFuture` | 77 ms |
| `async()` với `setAutoFlushCommands(false)`, `flushCommands()` một lần | 57 ms |

Tuần tự đồng bộ: 10.000 × 0,44 ms ≈ 4,4 giây, gần như toàn bộ là thời gian chờ mạng; Redis xử lý mỗi lệnh chỉ vài micro giây. Async gửi liên tục, nhanh hơn khoảng 57 lần. Tắt auto flush gom lệnh vào ít lần ghi socket hơn, nhanh thêm một chút. Đó là sự cố "ghi 10.000 key mất 4 giây". Trên mạng thật (RTT 1 ms giữa các máy), khác biệt còn lớn hơn.

`setAutoFlushCommands(false)` ảnh hưởng **cả kết nối**: nếu kết nối đang được thread khác dùng chung, lệnh của họ cũng bị giữ tới khi có `flushCommands()`. Chỉ dùng trên kết nối riêng của job.

**Hệ quả thực tế:** đường request đọc ghi vài lệnh thì dùng sync là đủ; job ghi hàng nghìn lệnh dùng async hoặc pipeline.

### 3.3 Lệnh chặn trên kết nối dùng chung

Redis không trả lời lệnh sau trên một kết nối khi lệnh trước chưa xong, và lệnh chặn (`BLPOP`, `BRPOP`, `BLMOVE`, `BZPOPMIN`, `XREAD BLOCK`, `WAIT`) có thể không xong trong nhiều giây.

Đã đo: một thread gọi `BLPOP empty-q 2` (chờ 2 giây trên hàng đợi rỗng) qua kết nối Lettuce; 100 ms sau, thread khác gọi `GET cnt` trên **cùng** kết nối: `GET` mất **1.972 ms**. Lệnh `GET` vốn tốn dưới 1 ms phải chờ `BLPOP` hết timeout.

Khi ứng dụng dùng Lettuce trực tiếp với một kết nối chung, một worker `BLPOP 5` làm mọi lệnh Redis của cả service chậm tới 5 giây. Đó là sự cố "mọi lệnh chậm đều 5 giây". Spring Data Redis tránh điều này cho các lệnh nó biết: `LettuceConnection` chạy lệnh chặn (`bLPop`, `bRPop`, `bLMove`...) và transaction trên một kết nối riêng (dedicated connection) thay vì kết nối dùng chung. Nhưng khi gọi lệnh chặn qua `execute` với lệnh thô, dùng native connection của Lettuce, hoặc dùng Lettuce trực tiếp, bạn phải tự đảm bảo. Tách hẳn một factory cho worker (mục 4.2) làm điều đó rõ ràng và không phụ thuộc chi tiết cài đặt.

Cách đúng: lệnh chặn chạy trên một **kết nối riêng** (Lettuce: `client.connect()` thứ hai dành cho worker; Spring: một `LettuceConnectionFactory` riêng với `shareNativeConnection=false` cho template của worker).

**Hệ quả thực tế:** không bao giờ để lệnh chặn đi chung kết nối với lệnh của request.

### 3.4 Jedis: instance không thread-safe và pool

Một instance `Jedis` bọc **một** socket và không đồng bộ hoá: hai thread dùng chung sẽ ghi lệnh xen kẽ và đọc nhầm phản hồi của nhau.

Đã đo: một `Jedis` dùng chung bởi 4 thread, mỗi thread 500 lệnh `INCR`: **cả 2.000 lệnh lỗi** với `JedisConnectionException` (giao thức bị xáo trộn, kết nối hỏng). Đó là sự cố "Jedis singleton" của ShopNow.

Cách dùng đúng:

- **`JedisPooled`** (Jedis 4 trở lên): một object thread-safe, mỗi lệnh tự mượn kết nối từ pool và trả lại. Đã đo: `JedisPooled` với `maxTotal=2`, 8 thread × 500 `INCR`: kết quả đúng `4000`.
- **`JedisPool`**: `try (Jedis j = pool.getResource()) { ... }` khi cần nhiều lệnh trên cùng kết nối (transaction, pipeline).

Pool có giới hạn và cách chờ. Mặc định của Jedis 6.0 (đọc từ `ConnectionPoolConfig`): `maxTotal = 8`, `maxWait = -1` (**chờ vô hạn**), socket timeout 2.000 ms. Với 50 thread request và pool 8 kết nối, khi Redis chậm, 42 thread đứng chờ không giới hạn. Đó là sự cố "request treo vô hạn khi pool cạn". Đã thử pool `maxTotal=2`, `maxWait=200 ms`, mượn 2 kết nối rồi mượn tiếp: lỗi `JedisException: Could not get a resource from the pool` sau **204 ms**.

**Hệ quả thực tế:** với Jedis, luôn dùng pool; đặt `maxWait` hữu hạn và `maxTotal` theo số thread đồng thời thật sự gọi Redis.

### 3.5 Timeout

Hai loại timeout cần đặt:

| Timeout | Lettuce | Jedis |
|---|---|---|
| Kết nối (TCP connect) | `SocketOptions.connectTimeout` (mặc định 10 s) | `connectionTimeout` (mặc định 2 s) |
| Lệnh (chờ phản hồi) | `RedisURI.timeout` / `TimeoutOptions` (mặc định **60 s**) | `socketTimeout` (mặc định 2 s) |

Đã đọc từ Lettuce 6.6: `RedisURI.create("redis://...").getTimeout()` là `PT1M` (60 giây). Với mặc định này, khi Redis treo, mỗi lệnh giữ thread gọi một phút. Đó là sự cố "service treo một phút". Spring Boot dùng `spring.data.redis.timeout` để đặt timeout lệnh cho cả hai client.

Đã thử Lettuce với timeout 300 ms, rồi `docker pause` Redis (kết nối TCP còn, server không trả lời): lệnh `GET` ném `RedisCommandTimeoutException` sau **311 ms**.

Chọn timeout: đủ lớn hơn độ trễ bình thường cao nhất (p99.9) của lệnh nhanh, đủ nhỏ để không giữ thread request lâu; thường vài trăm mili giây tới 1–2 giây cho cache. Timeout là chỗ bắt đầu; cách xử lý khi Redis lỗi (fallback về database, circuit breaker) nằm ở bài [Spring Data Redis](spring-data-redis-basics), mục 4.5.

**Hệ quả thực tế:** không giữ timeout mặc định 60 giây của Lettuce; đặt `spring.data.redis.timeout` theo đo đạc.

### 3.6 Pipelining

**Pipelining** là gửi nhiều lệnh liên tiếp mà không chờ phản hồi từng lệnh, rồi đọc các phản hồi sau. Nó cắt chi phí RTT, không làm các lệnh thành nguyên tử (lệnh của client khác vẫn có thể xen giữa).

- **Lettuce**: async API vốn đã pipeline; gom chặt hơn bằng `setAutoFlushCommands(false)` + `flushCommands()` trên kết nối riêng.
- **Jedis**: `Pipeline p = jedis.pipelined(); p.set(...); ...; p.sync();` hoặc `jedisPooled.pipelined()`.
- **Spring Data Redis**: `redisTemplate.executePipelined(...)` cho cả hai client.

Giới hạn số lệnh mỗi lô (vài trăm tới vài nghìn): một lô quá lớn làm client và server tốn bộ nhớ đệm phản hồi.

Sơ đồ dưới đây theo hai thread dùng chung một kết nối Lettuce khi một thread gọi lệnh chặn.

```flow
title: Lệnh chặn trên kết nối Lettuce dùng chung làm lệnh khác chờ theo
actors: Thread worker, Thread request, Kết nối Lettuce dùng chung, Redis
Thread worker -> Kết nối Lettuce dùng chung: BLPOP empty-q 2
Kết nối Lettuce dùng chung -> Redis: BLPOP empty-q 2 | Redis giữ lệnh, chờ phần tử tối đa 2 giây.
Thread request -> Kết nối Lettuce dùng chung: GET cnt (100 ms sau)
Kết nối Lettuce dùng chung -> Redis: GET cnt | Redis không xử lý: lệnh trước trên kết nối này chưa xong.
Redis --> Kết nối Lettuce dùng chung: BLPOP hết hạn: (nil)
Redis --> Kết nối Lettuce dùng chung: GET → 16000
Kết nối Lettuce dùng chung --> Thread request: 16000 sau 1.972 ms | Một lệnh dưới 1 ms phải chờ gần 2 giây.
note: Sửa: lệnh chặn chạy trên kết nối riêng của worker
```

**Hệ quả thực tế:** job ghi nhiều dùng pipeline theo lô; lệnh cần nguyên tử dùng `MULTI` hoặc Lua, không phải pipeline.

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Mọi số đo ở mục 3 chạy với Lettuce 6.6.0, Jedis 6.0.0 (phiên bản Spring Boot 3.5.7 quản lý), Redis 8.2 trong Docker.

### 4.1 Spring Boot với Lettuce: cấu hình tối thiểu đúng

Bối cảnh: sửa sự cố "service treo một phút khi Redis có sự cố".

```yaml
spring:
  data:
    redis:
      host: redis.internal
      port: 6379
      timeout: 500ms                 # timeout lệnh: không để mặc định 60 s của Lettuce
      connect-timeout: 1s
      client-type: lettuce           # mặc định; ghi rõ cho dễ đọc
```

Với Lettuce, thêm vài tuỳ chọn client qua bean tuỳ biến:

```java
@Bean
LettuceClientConfigurationBuilderCustomizer lettuceCustomizer() {
    return builder -> builder.clientOptions(ClientOptions.builder()
            .socketOptions(SocketOptions.builder()
                    .connectTimeout(Duration.ofSeconds(1))
                    .keepAlive(true)                                   // phát hiện kết nối chết
                    .build())
            .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)  // không xếp hàng lệnh vô hạn khi mất kết nối
            .build());
}
```

`REJECT_COMMANDS` làm lệnh lỗi ngay khi kết nối đang ngắt, thay vì xếp hàng trong bộ nhớ chờ kết nối lại (hàng đợi đó có thể làm JVM hết bộ nhớ, bài [Vận hành Redis production](redis-production-operations), mục 5.3). Chọn hành vi này khi ứng dụng có fallback cho Redis lỗi.

### 4.2 Kết nối riêng cho lệnh chặn

Bối cảnh: sửa sự cố "mọi lệnh chậm đều 5 giây".

```java
@Configuration
class BlockingRedisConfig {
    @Bean
    LettuceConnectionFactory blockingConnectionFactory(RedisProperties props) {
        var f = new LettuceConnectionFactory(new RedisStandaloneConfiguration(props.getHost(), props.getPort()),
                LettuceClientConfiguration.builder()
                        .commandTimeout(Duration.ofSeconds(10))      // > timeout của lệnh chặn (5 s)
                        .build());
        f.setShareNativeConnection(false);                           // không dùng chung kết nối
        return f;
    }

    @Bean
    StringRedisTemplate blockingRedis(@Qualifier("blockingConnectionFactory") LettuceConnectionFactory f) {
        return new StringRedisTemplate(f);
    }
}
```

Hai điểm: timeout lệnh của factory này phải **lớn hơn** timeout của lệnh chặn (nếu không, client báo timeout trước khi Redis kịp trả `nil`); và factory này chỉ được inject vào worker, phần còn lại của ứng dụng dùng template mặc định. Vì factory thứ hai không phải bean mặc định duy nhất, đánh dấu factory mặc định bằng `@Primary` nếu Spring Boot báo có nhiều bean.

Với Lettuce trực tiếp (không Spring): tạo `client.connect()` thứ hai cho worker.

### 4.3 Jedis đúng cách

Bối cảnh: sửa sự cố "Jedis singleton" và "pool cạn treo vô hạn".

```java
ConnectionPoolConfig pool = new ConnectionPoolConfig();
pool.setMaxTotal(32);                         // theo số thread đồng thời gọi Redis
pool.setMaxIdle(32);
pool.setMinIdle(4);
pool.setMaxWait(Duration.ofMillis(200));      // không chờ vô hạn khi pool cạn
pool.setTestWhileIdle(true);

DefaultJedisClientConfig client = DefaultJedisClientConfig.builder()
        .connectionTimeoutMillis(1000)
        .socketTimeoutMillis(500)             // timeout lệnh
        .build();

JedisPooled redis = new JedisPooled(pool, new HostAndPort("redis.internal", 6379), client);   // thread-safe, singleton
redis.incr("views:p1001");                    // mỗi lệnh tự mượn và trả kết nối
```

Khi cần nhiều lệnh trên một kết nối (transaction có `WATCH`):

```java
try (Jedis j = jedisPool.getResource()) {     // trả về pool khi đóng
    j.watch("stock:sku-1001");
    // ... đọc, kiểm tra, MULTI/EXEC
}
```

Không bao giờ giữ một instance `Jedis` làm trường của bean dùng chung.

Với Spring Boot: thêm `redis.clients:jedis`, bỏ `io.lettuce:lettuce-core` khỏi `spring-boot-starter-data-redis`, đặt `spring.data.redis.client-type: jedis` và `spring.data.redis.jedis.pool.*` (`max-active`, `max-wait`); `RedisTemplate` dùng pool tự động.

### 4.4 Job nạp dữ liệu bằng async

Bối cảnh: sửa sự cố "ghi 10.000 key mất 4 giây".

```java
try (StatefulRedisConnection<String, String> conn = redisClient.connect()) {   // kết nối riêng cho job
    RedisAsyncCommands<String, String> async = conn.async();
    conn.setAutoFlushCommands(false);                                            // an toàn: kết nối của riêng job
    List<RedisFuture<?>> batch = new ArrayList<>(1000);
    for (Product p : products) {
        batch.add(async.set("cache:v4:product:" + p.id(), toJson(p), SetArgs.Builder.ex(3600)));
        if (batch.size() == 1000) {
            conn.flushCommands();
            LettuceFutures.awaitAll(Duration.ofSeconds(10), batch.toArray(new RedisFuture[0]));
            batch.clear();
        }
    }
    conn.flushCommands();
    LettuceFutures.awaitAll(Duration.ofSeconds(10), batch.toArray(new RedisFuture[0]));
}
```

Theo số đo ở mục 3.2, 10.000 lệnh giảm từ khoảng 4,4 giây xuống dưới 0,1 giây trên máy dev. Chia lô 1.000 để giới hạn bộ nhớ đệm và để lỗi một lô được phát hiện sớm. Với Spring Data Redis, `executePipelined` cho kết quả tương tự mà không cần chạm Lettuce trực tiếp.

### 4.5 Kiểm chứng hành vi khi Redis treo

Bối cảnh: biết chắc service làm gì khi Redis có sự cố, trước khi nó xảy ra trên production.

Trong test tích hợp với Testcontainers:

```java
@Test
void redisHangDoesNotBlockRequestsLongerThanTimeout() {
    redisContainer.getDockerClient().pauseContainerCmd(redisContainer.getContainerId()).exec();   // Redis treo
    try {
        long t0 = System.nanoTime();
        assertThatThrownBy(() -> redis.opsForValue().get("any"))
                .hasRootCauseInstanceOf(RedisCommandTimeoutException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(1));
        assertThat(productService.find(1001)).isPresent();          // fallback về database vẫn chạy
    } finally {
        redisContainer.getDockerClient().unpauseContainerCmd(redisContainer.getContainerId()).exec();
    }
}
```

`docker pause` mô phỏng kiểu sự cố khó nhất: kết nối TCP còn, server không trả lời (giống Redis đứng vì lệnh nặng, hay mạng mất gói). Thử nghiệm ở mục 3.5 cho thấy Lettuce với timeout 300 ms ném lỗi sau 311 ms; test này giữ hành vi đó không bị ai đổi ngược về mặc định.

### 4.6 Metric của client

Bối cảnh: phát hiện vấn đề phía client trước khi người dùng thấy.

- **Lettuce**: bật `CommandLatencyRecorder` hoặc tích hợp Micrometer (`MicrometerCommandLatencyRecorder`, hoặc observation của Spring Boot): độ trễ theo lệnh (`lettuce.command.completion`), số lệnh.
- **Jedis**: metric của pool (Apache Commons Pool): số kết nối đang mượn, số thread đang chờ, thời gian chờ mượn.

Cảnh báo tối thiểu: p99 độ trễ lệnh Redis vượt ngưỡng (ví dụ 50 ms cho cache); với Jedis, số thread chờ pool khác 0 kéo dài; số lỗi timeout tăng.


### 4.7 Cấu hình qua Spring Boot và kiểm tra khi khởi động

Bối cảnh: các quyết định ở mục 4.1–4.3 cần được kiểm tra tự động, không chỉ nằm trong tài liệu.

Một test khởi động context và khẳng định cấu hình client đúng như quy ước:

```java
@SpringBootTest
class RedisClientConfigTest {
    @Autowired LettuceConnectionFactory defaultFactory;
    @Autowired @Qualifier("blockingConnectionFactory") LettuceConnectionFactory blockingFactory;

    @Test
    void commandTimeoutIsNotTheLettuceDefault() {
        Duration timeout = defaultFactory.getClientConfiguration().getCommandTimeout();
        assertThat(timeout).isLessThanOrEqualTo(Duration.ofSeconds(2));         // không phải 60 s
    }

    @Test
    void blockingFactoryDoesNotShareConnectionAndOutlivesBlockingTimeout() {
        assertThat(blockingFactory.getShareNativeConnection()).isFalse();
        assertThat(blockingFactory.getClientConfiguration().getCommandTimeout())
                .isGreaterThan(Duration.ofSeconds(5));                           // > timeout của BLMOVE
    }
}
```

Với Jedis, test tương tự đọc `JedisPooled` hoặc `JedisConnectionFactory` và khẳng định `maxWait` hữu hạn, `maxTotal` đúng quy ước.

Thêm một kiểm tra lúc khởi động trong ứng dụng (health indicator của Spring Boot Actuator đã có sẵn cho Redis): readiness chỉ chuyển `UP` khi `PING` tới Redis thành công trong thời gian timeout. Nhưng cân nhắc: nếu Redis chỉ là cache có fallback, đừng để Redis lỗi làm pod không sẵn sàng, vì khi đó mọi pod cùng rời khỏi load balancer; tách nhóm health (`management.endpoint.health.group.readiness.include`) để Redis không nằm trong readiness của service dùng Redis làm cache.

Bảng tổng hợp cấu hình ShopNow chọn cho service dùng Redis làm cache:

| Thuộc tính | Giá trị | Lý do |
|---|---|---|
| `spring.data.redis.timeout` | 500 ms | Cache: lỗi nhanh, fallback về database |
| `spring.data.redis.connect-timeout` | 1 s | Không treo lúc khởi động |
| `disconnectedBehavior` | `REJECT_COMMANDS` | Không xếp hàng lệnh vô hạn khi mất kết nối |
| `keepAlive` | `true` | Phát hiện kết nối chết |
| Factory cho lệnh chặn | Riêng, timeout 10 s | Không dùng chung kết nối |

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đến từ việc không biết mô hình kết nối của client đang dùng.

### 5.1 Lệnh chặn trên kết nối Lettuce dùng chung

- **Triệu chứng:** mọi lệnh Redis của service chậm đúng bằng timeout của lệnh chặn.
- **Nguyên nhân:** Redis trả lời theo thứ tự trên một kết nối (mục 3.3; đo được `GET` chờ 1.972 ms sau `BLPOP 2`).
- **Cách phát hiện:** độ trễ lệnh tăng đều một con số cố định; `CLIENT LIST` thấy kết nối ở trạng thái blocked.
- **Cách sửa:** kết nối riêng cho lệnh chặn (mục 4.2).

### 5.2 Dùng chung một instance Jedis

- **Triệu chứng:** `JedisConnectionException`, phản hồi sai kiểu, kết quả của request này trả cho request khác.
- **Nguyên nhân:** `Jedis` không thread-safe (mục 3.4; đo được 2.000/2.000 lệnh lỗi).
- **Cách phát hiện:** tìm `new Jedis(` được giữ làm trường hoặc bean.
- **Cách sửa:** `JedisPooled`, hoặc `JedisPool` với try-with-resources.

### 5.3 Pool Jedis chờ vô hạn

- **Triệu chứng:** khi Redis chậm, thread request treo không giới hạn; thread pool web cạn.
- **Nguyên nhân:** `maxWait` mặc định -1 (mục 3.4).
- **Cách phát hiện:** thread dump thấy nhiều thread chờ trong `GenericObjectPool.borrowObject`.
- **Cách sửa:** `maxWait` hữu hạn (vài trăm ms); `maxTotal` theo đo đạc.

### 5.4 Timeout mặc định 60 giây của Lettuce

- **Triệu chứng:** Redis có sự cố, mỗi request giữ thread một phút; service sập theo.
- **Nguyên nhân:** không đặt `spring.data.redis.timeout` (mục 3.5).
- **Cách phát hiện:** thời gian lỗi đúng 60 giây trong log.
- **Cách sửa:** timeout vài trăm ms tới 1–2 giây; test bằng `docker pause` (mục 4.5).

### 5.5 Gửi lệnh tuần tự đồng bộ trong job lớn

- **Triệu chứng:** job ghi hay đọc hàng nghìn key chậm bất thường trong khi Redis rảnh.
- **Nguyên nhân:** mỗi lệnh chờ một RTT (mục 3.2; 10.000 lệnh 4,4 giây so với 77 ms async).
- **Cách phát hiện:** thời gian job ≈ số lệnh × RTT.
- **Cách sửa:** async, pipeline theo lô, hoặc lệnh nhiều key (`MGET`, `MSET`).

:::pitfall Tắt auto flush trên kết nối dùng chung
`setAutoFlushCommands(false)` áp cho cả kết nối: nếu đó là kết nối Lettuce dùng chung của ứng dụng, lệnh của mọi request bị giữ lại tới lần `flushCommands()` kế tiếp, và nếu không ai gọi thì các lệnh đó không bao giờ được gửi, chỉ hết timeout. Chỉ tắt auto flush trên kết nối riêng của job.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn.

**Lettuce và Jedis:**

| | Lettuce | Jedis |
|---|---|---|
| Thread-safe | Kết nối thread-safe | `Jedis` không; `JedisPooled` có |
| Số kết nối | Một cho lệnh thường | Theo pool |
| Lệnh chặn | Kết nối riêng | Một kết nối mượn từ pool |
| Async, reactive | Có | Không (sync, pipeline) |
| Timeout lệnh mặc định | 60 s | 2 s |
| Pool mặc định | Không cần | `maxTotal` 8, chờ vô hạn |
| API module Redis 8 | Lệnh tuỳ biến | Có sẵn |

**Cách gửi nhiều lệnh (10.000 `SET`, máy dev, đo được):**

| Cách | Thời gian | Nguyên tử |
|---|---|---|
| Sync tuần tự | 4.415 ms | Không |
| Async | 77 ms | Không |
| Async + flush thủ công | 57 ms | Không |
| `MULTI`/`EXEC` hoặc Lua | Một vòng mạng | Có |

**Cây quyết định nhanh:**

```text
Dùng Redis từ Java?
├─ Spring Boot, lệnh thường              → Lettuce mặc định; đặt spring.data.redis.timeout
├─ Có lệnh chặn (hàng đợi)                → kết nối/factory riêng, timeout lớn hơn timeout lệnh chặn
├─ Job đọc/ghi hàng nghìn key             → async / executePipelined / MGET-MSET, theo lô
├─ Dùng nhiều Query Engine, JSON, Bloom   → Jedis (JedisPooled) hoặc lệnh tuỳ biến với Lettuce
├─ Dùng Jedis                             → JedisPooled singleton; maxWait hữu hạn; không giữ Jedis dùng chung
└─ Mọi trường hợp                         → test hành vi khi Redis treo (docker pause), metric độ trễ
```

## 7. Góc phỏng vấn

Câu hỏi về client Redis thường là "Lettuce và Jedis khác nhau thế nào". Người phỏng vấn muốn thấy bạn hiểu mô hình kết nối và hệ quả của nó.

:::interview "Lettuce và Jedis khác nhau thế nào? Lettuce có cần connection pool không?"
**Cấu trúc câu trả lời:**

1. Lettuce dựa trên Netty, một kết nối thread-safe dùng chung cho mọi thread, lệnh được pipeline tự nhiên; có sync, async, reactive.
2. Jedis dùng socket chặn, một `Jedis` không thread-safe; nhiều thread phải dùng pool (`JedisPooled`, `JedisPool`).
3. Lettuce không cần pool cho lệnh thường; cần kết nối riêng (hoặc pool) cho lệnh chặn và transaction dùng `WATCH`, vì trên một kết nối Redis trả lời theo thứ tự.
4. Timeout: Lettuce mặc định 60 giây, Jedis 2 giây; luôn đặt tường minh.
5. Spring Boot mặc định Lettuce.

**Điểm cộng:** số đo (một kết nối 16 thread vẫn đúng; lệnh chặn làm `GET` chờ gần 2 giây); pool Jedis mặc định chờ vô hạn; `REJECT_COMMANDS` khi mất kết nối.

**Câu trả lời bị trừ điểm:** "Lettuce nhanh hơn vì async" mà không nói mô hình kết nối.
:::

:::interview "Job ghi 1 triệu key vào Redis chạy rất chậm dù Redis rảnh. Vì sao và sửa thế nào?"
**Trả lời:** gửi lệnh đồng bộ tuần tự thì mỗi lệnh chờ một vòng mạng; Redis xử lý mỗi lệnh vài micro giây nhưng RTT là hàng trăm micro giây tới mili giây, nên thời gian ≈ số lệnh × RTT (đo được 10.000 `SET` mất 4,4 giây tuần tự so với 77 ms async). Sửa bằng pipelining: Lettuce async (có thể tắt auto flush trên kết nối riêng của job), Jedis `pipelined()`, Spring `executePipelined`, hoặc lệnh nhiều key (`MSET`); chia lô vài trăm tới vài nghìn lệnh. Pipelining không nguyên tử; cần nguyên tử thì `MULTI` hoặc Lua.

**Câu trả lời bị trừ điểm:** "tăng số thread lên 100".
:::

## Key takeaways

- Lettuce dùng một kết nối thread-safe chung cho mọi thread; Jedis cần pool vì một instance `Jedis` không thread-safe.
- Redis trả lời theo thứ tự trên một kết nối: lệnh chặn trên kết nối Lettuce dùng chung làm mọi lệnh khác chờ theo.
- Đặt timeout tường minh: Lettuce mặc định 60 giây; pool Jedis mặc định chờ vô hạn khi cạn.
- Lệnh đồng bộ tuần tự tốn một vòng mạng mỗi lệnh; job lớn dùng async, pipeline hoặc lệnh nhiều key.
- Kiểm chứng hành vi khi Redis treo bằng `docker pause` trong test, và theo dõi độ trễ lệnh phía client.
