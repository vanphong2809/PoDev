---
id: art-redis-keyspace-notifications
slug: redis-keyspace-notifications
title: "Keyspace notification trong Redis: nghe thay đổi key và giới hạn của nó"
summary: "Keyspace notification gửi sự kiện khi key thay đổi hay hết hạn: cấu hình notify-keyspace-events, kênh keyspace và keyevent, sự kiện expired tới muộn bao lâu, bị mất khi nào, giới hạn trong Cluster, và dùng thay bằng gì."
topic: redis
subtopic: "Nền tảng"
level: basic
readTimeMin: 26
tags: [redis, keyspace-notifications, pubsub, expiration, cache-invalidation]
updatedAt: 2026-12-05
relatedQuestions: [q-redis-51, q-redis-52]
relatedArticles: [redis-pubsub-streams, redis-fundamentals]
---

"Khi giữ chỗ hết hạn thì giải phóng ghế", "khi giá sản phẩm đổi thì xoá cache cục bộ của mọi instance": nghe sự kiện từ chính Redis có vẻ là lời giải tự nhiên. Redis có tính năng đó: **keyspace notification**, phát một message Pub/Sub mỗi khi một key bị sửa, xoá hay hết hạn. Nhưng tính năng này mang theo mọi giới hạn của Pub/Sub (không ai nghe là mất), sự kiện hết hạn tới **sau** thời hạn một khoảng không cố định, và trong Redis Cluster mỗi node chỉ phát sự kiện của key nó giữ. Bài này đi qua cách bật, cách nghe, và những số đo cho thấy khi nào có thể dùng, khi nào phải chọn cách khác; mọi thử nghiệm chạy trên Redis 8.2.

## 1. Tổng quan: keyspace notification là gì và dùng vào việc gì

Mục này trả lời: tính năng này phát những sự kiện nào, ai nhận được, và vì sao nó không phải một hàng đợi sự kiện đáng tin.

### 1.1 Vấn đề cần giải quyết

**ShopNow** từng dựa vào keyspace notification ở vài chỗ và gặp các vấn đề sau:

- **Ghế không được giải phóng.** Service bán vé lưu giữ chỗ bằng `SET hold:show77:A1 <khách> EX 480` và một listener nghe sự kiện `expired` để giải phóng ghế. Khi listener deploy lại, mọi giữ chỗ hết hạn trong lúc đó không bao giờ được xử lý.
- **Nhắc thanh toán tới muộn.** Đơn hết hạn thanh toán 30 phút được nhắc bằng sự kiện `expired`; giờ cao điểm, sự kiện tới muộn hàng trăm mili giây tới vài giây.
- **Listener nhận sự kiện nhưng không đọc được giá trị.** Khi nhận `expired` cho `hold:show77:A1`, key đã bị xoá, không còn biết khách nào đã giữ.
- **Không nhận được sự kiện nào** dù đã subscribe đúng kênh: tính năng mặc định tắt.
- **Trong Redis Cluster chỉ nhận một phần sự kiện**: listener kết nối tới một node.
- **CPU Redis tăng** sau khi bật mọi loại sự kiện (`KEA`) để nghe một loại.

### 1.2 Keyspace notification là gì

**Keyspace notification** là tính năng Redis tự **PUBLISH** một message vào kênh Pub/Sub đặc biệt mỗi khi một lệnh làm thay đổi một key (hoặc key hết hạn, bị loại khi thiếu bộ nhớ). Có hai loại kênh cho mỗi sự kiện:

| Loại kênh | Tên kênh | Nội dung message | Dùng khi |
|---|---|---|---|
| **Keyspace** | `__keyspace@<db>__:<key>` | Tên sự kiện (`set`, `del`, `expired`...) | Nghe mọi thay đổi của **một key** (hoặc mẫu key) |
| **Keyevent** | `__keyevent@<db>__:<sự kiện>` | Tên key | Nghe **một loại sự kiện** trên mọi key |

Tính năng **mặc định tắt** (`notify-keyspace-events` rỗng). Bật bằng một chuỗi ký tự chọn loại kênh và loại sự kiện:

| Ký tự | Ý nghĩa |
|---|---|
| `K` | Phát trên kênh keyspace |
| `E` | Phát trên kênh keyevent |
| `g` | Lệnh chung: `DEL`, `EXPIRE`, `RENAME`... |
| `$` | Lệnh String |
| `l`, `s`, `h`, `z`, `t` | List, Set, Hash, Sorted set, Stream |
| `x` | Sự kiện **hết hạn** (`expired`) |
| `e` | Sự kiện **bị loại** khi thiếu bộ nhớ (`evicted`) |
| `n` | Key mới được tạo (không nằm trong `A`) |
| `A` | Bí danh cho `g$lshzxetd` (gần như mọi thứ) |

Ví dụ `Ex` là "kênh keyevent, chỉ sự kiện hết hạn"; `KEA` là "cả hai loại kênh, mọi sự kiện".

Vì đi qua **Pub/Sub**, message chỉ tới những client **đang** subscribe tại thời điểm phát: không lưu, không gửi lại, không xác nhận.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới loa phát thanh của một toà nhà: mỗi khi có chuyện ở phòng nào ("phòng 301 vừa đổi khoá", "phòng 512 hết hạn thuê"), loa đọc lên một lần. Ai đang đứng trong toà nhà và nghe đúng loa thì biết; ai đang ra ngoài thì không bao giờ biết, loa không đọc lại. Thông báo "hết hạn thuê" chỉ được đọc khi bảo vệ **đi tuần tới** phòng đó và thấy đã quá hạn, nên có thể muộn sau thời điểm hết hạn thật một chút. Và toà nhà có nhiều cánh (Cluster) thì mỗi cánh có loa riêng.

Phép so sánh đúng ở chỗ: phát một lần, không lưu, phụ thuộc lúc bảo vệ đi tuần. Nó thiếu một điểm: thông báo chỉ nói **phòng nào**, không nói trong phòng có gì, vì đồ đã được dọn đi.

**Vị trí trong hệ thống.**

```text
 Ứng dụng ghi:  SET hold:show77:A1 c901 EX 480
                                │
                                ▼
 Redis ── (key hết hạn, phát hiện khi truy cập hoặc khi chu kỳ dọn lấy mẫu trúng) ──┐
   │ notify-keyspace-events = "Ex"                                                   │
   │ PUBLISH __keyevent@0__:expired "hold:show77:A1"   ◀──────────────────────────────┘
   ▼
 Listener đang SUBSCRIBE (nếu có) nhận "hold:show77:A1"
 Listener đang deploy / mất kết nối → message mất, Redis không gửi lại
```

### 1.3 Dùng để làm gì

Những chỗ keyspace notification hợp:

- **Xoá cache cục bộ (L1) gần đúng**: một instance đổi giá, các instance khác nghe sự kiện `set` hoặc `del` trên `price:*` để xoá bản trong JVM; sự kiện mất thì cache cục bộ vẫn có TTL ngắn làm lưới an toàn.
- **Gỡ lỗi và quan sát**: xem key nào đang bị sửa, bị loại, trong môi trường dev.
- **Tín hiệu tăng tốc** cho một cơ chế chính khác: nghe `expired` để xử lý sớm, nhưng việc thật vẫn do một job quét định kỳ đảm bảo.

### 1.4 Vì sao không nên dựa vào nó cho việc quan trọng

| Yêu cầu | Keyspace notification | Cách đúng |
|---|---|---|
| Không mất sự kiện | Mất khi không ai subscribe | Streams, Kafka, outbox |
| Xử lý đúng thời điểm | `expired` tới muộn, không cố định | Sorted set với điểm là thời điểm + worker quét |
| Biết giá trị lúc hết hạn | Không (key đã bị xoá) | Lưu dữ liệu ở chỗ khác (Hash, database) |
| Chạy trên Cluster | Phải subscribe mọi node | Cơ chế không phụ thuộc node |
| Xoá cache cục bộ chính xác | Gần đúng | Client-side caching (`CLIENT TRACKING`) hoặc TTL ngắn |

**Khi nào không dùng:** mọi luồng nghiệp vụ mà mất một sự kiện là sai dữ liệu (giải phóng ghế, huỷ đơn, hoàn tiền).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Redis cơ bản](redis-fundamentals) (TTL và cách key hết hạn), [Pub/Sub và Streams](redis-pubsub-streams).

- **Mục 2**: thuật ngữ và mô hình tư duy "loa phát một lần".
- **Mục 3**: bật và chọn sự kiện, hai loại kênh, sự kiện `expired` tới khi nào, khi nào message bị mất, Cluster, chi phí.
- **Mục 4**: nghe sự kiện từ `redis-cli` và Spring, xoá cache cục bộ, thay sự kiện `expired` bằng sorted set cho giữ chỗ, giữ dữ liệu khi key hết hạn, `CLIENT TRACKING`.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **notify-keyspace-events** | Cấu hình chọn loại sự kiện được phát | `Ex` |
| **Kênh keyspace** | Kênh theo key, message là tên sự kiện | `__keyspace@0__:cart:901` |
| **Kênh keyevent** | Kênh theo sự kiện, message là tên key | `__keyevent@0__:expired` |
| **PSUBSCRIBE** | Subscribe theo mẫu kênh | `__keyevent@0__:*` |
| **Lazy expiration** | Key hết hạn bị xoá khi có lệnh truy cập nó | |
| **Active expiration** | Chu kỳ nền lấy mẫu key có TTL và xoá key đã hết hạn | Chạy theo `hz` (mặc định 10 lần/giây) |
| **Fire-and-forget** | Gửi một lần, không lưu, không xác nhận | Pub/Sub |
| **Client-side caching** | Redis báo client khi key client đã đọc bị đổi | `CLIENT TRACKING ON` |

**Mô hình tư duy: sự kiện được phát lúc Redis XOÁ key, không phải lúc TTL chạm 0.**

```text
 t = hạn        TTL chạm 0: key "đã hết hạn" về mặt logic, CHƯA có sự kiện
 t = hạn + δ    Redis xoá key khi:
                  - có lệnh chạm vào key (lazy), hoặc
                  - chu kỳ dọn (10 lần/giây) lấy mẫu trúng key (active)
                → lúc đó mới PUBLISH "expired"
 δ phụ thuộc số key có TTL, tải của Redis: đo được từ vài chục tới vài trăm mili giây
 Message chỉ tới client đang subscribe đúng lúc PUBLISH
```

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: bật sự kiện, hai loại kênh, thời điểm của `expired`, khi nào mất message, Cluster, và chi phí.

### 3.1 Bật và chọn sự kiện

Đã kiểm tra trên Redis 8.2: `CONFIG GET notify-keyspace-events` trả chuỗi rỗng: tính năng tắt mặc định. Đó là lý do sự cố "subscribe đúng kênh mà không nhận gì".

Bật lúc chạy (mất khi khởi động lại nếu không ghi vào file cấu hình):

```text
CONFIG SET notify-keyspace-events Ex      # chỉ sự kiện hết hạn, kênh keyevent
```

Hoặc trong `redis.conf`:

```text
notify-keyspace-events Ex
```

Chọn **ít nhất có thể**. `KEA` bật mọi sự kiện trên mọi lệnh ghi: mỗi `SET`, `HSET`, `INCR` đều kèm một hoặc hai lần `PUBLISH`. Với dịch vụ managed (ElastiCache, Azure Cache), cấu hình đặt qua parameter group; một số dịch vụ không cho đổi.

Một chi tiết hay gây nhầm: chuỗi phải có `K` hoặc `E` thì mới phát. `x` một mình (không `K`, `E`) không phát gì.

**Hệ quả thực tế:** bật đúng loại sự kiện cần (`Ex` cho hết hạn), ghi vào cấu hình bền, ghi rõ trong tài liệu vận hành vì nó ảnh hưởng mọi lệnh ghi.

### 3.2 Hai loại kênh

Đã thử với `notify-keyspace-events KEA` và một listener `PSUBSCRIBE __key*@0__:*`, chạy các lệnh:

```text
SET order:5001:pay-deadline 1 PX 500
HSET cart:901 sku-1 2
DEL cart:901
```

Listener nhận (thời gian tính từ lúc gửi `SET`, mili giây):

```text
  0  __keyspace@0__:order:5001:pay-deadline   set
  0  __keyevent@0__:set                        order:5001:pay-deadline
  0  __keyspace@0__:order:5001:pay-deadline   expire
  0  __keyevent@0__:expire                     order:5001:pay-deadline
 71  __keyspace@0__:cart:901                   hset
 71  __keyevent@0__:hset                       cart:901
130  __keyspace@0__:cart:901                   del
130  __keyevent@0__:del                        cart:901
640  __keyspace@0__:order:5001:pay-deadline   expired
640  __keyevent@0__:expired                    order:5001:pay-deadline
```

Nhận xét:

- Mỗi thay đổi phát **hai** message (một mỗi loại kênh) khi bật cả `K` và `E`.
- `SET ... PX 500` phát cả `set` và `expire` (vì lệnh đặt thời hạn).
- Message **không chứa giá trị** của key, chỉ tên key hoặc tên sự kiện.
- `expired` của key hạn 500 ms tới sau khoảng 640 ms, tức muộn khoảng **140 ms** so với hạn.

Chọn kênh: nghe một loại sự kiện trên nhiều key thì dùng keyevent (`SUBSCRIBE __keyevent@0__:expired`, một kênh); nghe mọi thay đổi của một nhóm key thì dùng keyspace với `PSUBSCRIBE __keyspace@0__:price:*`.

**Hệ quả thực tế:** sự kiện chỉ nói "cái gì xảy ra với key nào"; muốn biết giá trị phải đọc key (nếu còn) hoặc lưu ở chỗ khác.

### 3.3 Sự kiện expired tới khi nào

Redis xoá key hết hạn theo hai cách (bài [Redis cơ bản](redis-fundamentals), mục 3.2):

1. **Lazy**: khi có lệnh truy cập key và thấy đã quá hạn.
2. **Active**: một chu kỳ nền chạy `hz` lần mỗi giây (mặc định 10) lấy mẫu các key có TTL, xoá key quá hạn, lặp lại nếu tỉ lệ quá hạn trong mẫu cao, có giới hạn thời gian mỗi chu kỳ để không chặn Redis.

Sự kiện `expired` được phát **khi key bị xoá**, không phải khi TTL chạm 0. Với key không ai truy cập, độ trễ phụ thuộc chu kỳ active.

Đã đo trên Redis 8.2 (`hz` 10):

| Thử nghiệm | Sự kiện `expired` tới sau hạn |
|---|---|
| Một key `PX 500`, không truy cập | khoảng 140 ms |
| 100.000 key cùng hạn `PXAT T`, không truy cập | sớm nhất 34 ms, trung vị 341 ms, p99 641 ms, muộn nhất 736 ms |

Với 100.000 key cùng hạn, Redis cần gần 0,75 giây để dọn hết vì mỗi chu kỳ dọn có giới hạn công việc. Trên Redis đang tải nặng, hoặc với số key lớn hơn, độ trễ còn lớn hơn. Đó là sự cố "nhắc thanh toán tới muộn" giờ cao điểm.

Một điểm ngược lại: nếu ứng dụng **đọc** key ngay sau hạn (ví dụ `GET hold:...`), lazy expiration xoá key và phát sự kiện ngay lúc đó; nghĩa là thời điểm sự kiện còn phụ thuộc cả việc ai đó có chạm vào key hay không.

**Hệ quả thực tế:** `expired` không phải bộ hẹn giờ chính xác; độ trễ từ vài chục tới vài trăm mili giây hoặc hơn, tăng theo số key cùng hết hạn và tải của Redis.

### 3.4 Khi nào message bị mất

Vì là Pub/Sub, message mất trong mọi trường hợp listener không đang subscribe:

- Listener chưa khởi động, đang deploy, hoặc đang khởi động lại.
- Kết nối Pub/Sub bị ngắt (mạng, Redis failover); trong lúc client kết nối lại và subscribe lại, mọi sự kiện mất.
- Listener xử lý chậm và bị Redis ngắt vì vượt giới hạn bộ đệm đầu ra của client Pub/Sub (`client-output-buffer-limit pubsub`, mặc định 32 MB cứng / 8 MB trong 60 giây): message trong bộ đệm mất.
- Failover sang replica: key hết hạn trên replica không phát sự kiện (replica không tự xoá key hết hạn mà chờ lệnh `DEL` từ master); sự kiện chỉ phát từ master hiện tại.

Có **nhiều** listener thì mỗi listener nhận **một bản** của mỗi sự kiện: nếu ba instance cùng nghe `expired` để giải phóng ghế, ghế được "giải phóng" ba lần. Không có cơ chế chia việc như consumer group.

Đó là sự cố "ghế không được giải phóng khi listener deploy" và là lý do chính để không dùng tính năng này cho việc quan trọng.

**Hệ quả thực tế:** coi mỗi sự kiện là "có thể tới, có thể không, có thể tới nhiều nơi"; xử lý phải idempotent và phải có cơ chế khác đảm bảo việc được làm.

### 3.5 Redis Cluster

Trong Cluster, mỗi node chỉ phát sự kiện cho key **thuộc slot nó giữ**, và Pub/Sub thường không phát tán sự kiện keyspace sang node khác. Listener kết nối tới một node chỉ nhận khoảng 1/N sự kiện (N là số master). Đó là sự cố "chỉ nhận một phần sự kiện".

Cách nghe đủ: kết nối và subscribe tới **mọi master**, và theo dõi thay đổi topology (thêm node, failover) để subscribe lại. Lettuce hỗ trợ việc này với `RedisClusterPubSubAsyncCommands` và tuỳ chọn nhận message từ mọi node (`setNodeMessagePropagation(true)`), nhưng vẫn phải xử lý lúc topology thay đổi.

**Hệ quả thực tế:** trên Cluster, keyspace notification phức tạp hơn nhiều; thêm một lý do để chọn cơ chế khác.

### 3.6 Chi phí

Mỗi sự kiện là một lần `PUBLISH`: Redis tạo message và gửi cho mọi subscriber khớp (kể cả qua `PSUBSCRIBE`, phải so mẫu). Không có subscriber thì chi phí nhỏ nhưng không bằng 0. Bật `KEA` trên Redis xử lý 100.000 lệnh ghi mỗi giây là thêm tới 200.000 message mỗi giây. Đó là sự cố "CPU tăng sau khi bật KEA".

Sơ đồ dưới đây theo một giữ chỗ ghế khi listener `expired` đang deploy lại.

```flow
title: Giữ chỗ hết hạn khi listener đang deploy: sự kiện mất, ghế không được giải phóng
actors: booking-service, Redis, Listener expired (pod mới), Ghế trong database
booking-service -> Redis: SET hold:show77:A1 c901 EX 480
Listener expired (pod mới) -x Listener expired (pod mới): pod cũ đã dừng, pod mới chưa SUBSCRIBE | Khoảng 20 giây không có ai nghe.
Redis -> Redis: hold:show77:A1 hết hạn; chu kỳ dọn xoá key
Redis -> Redis: PUBLISH __keyevent@0__:expired hold:show77:A1 | Không có subscriber: message mất.
Listener expired (pod mới) -> Redis: SUBSCRIBE __keyevent@0__:expired | Đã muộn: Redis không gửi lại.
Ghế trong database --> booking-service: ghế A1 vẫn ở trạng thái HELD
note: Sửa: giữ chỗ lưu thời hạn trong sorted set, worker quét định kỳ giải phóng; sự kiện chỉ là tín hiệu tăng tốc
```

**Hệ quả thực tế:** chỉ bật loại sự kiện cần; tắt khi không còn ai dùng.

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Lệnh đã chạy trên Redis 8.2; code Java dùng Spring Data Redis.

### 4.1 Nghe sự kiện bằng redis-cli để gỡ lỗi

Bối cảnh: xem nhanh key nào đang bị sửa trên môi trường dev.

```bash
redis-cli CONFIG SET notify-keyspace-events KEA
redis-cli --csv PSUBSCRIBE '__keyspace@0__:cart:*'
# ở terminal khác: thao tác với giỏ hàng, quan sát sự kiện hset, hincrby, del, expired
redis-cli CONFIG SET notify-keyspace-events ""     # tắt khi xong
```

Trên production, `MONITOR` hay bật `KEA` để gỡ lỗi đều có chi phí đáng kể; dùng trong thời gian ngắn và tắt ngay.

### 4.2 Nghe sự kiện trong Spring

Bối cảnh: một listener cần thiết cho việc gần đúng (xoá cache cục bộ, mục 4.3).

```java
@Configuration
class KeyspaceListenerConfig {
    @Bean
    RedisMessageListenerContainer keyspaceContainer(RedisConnectionFactory cf, LocalPriceCache cache) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(cf);
        container.addMessageListener((message, pattern) -> {
            String channel = new String(message.getChannel(), StandardCharsets.UTF_8);   // __keyspace@0__:price:1001
            String key = channel.substring(channel.indexOf(':') + 1);                    // price:1001
            cache.evict(key);                                                             // idempotent
        }, new PatternTopic("__keyspace@0__:price:*"));
        return container;
    }
}
```

`RedisMessageListenerContainer` giữ một kết nối Pub/Sub riêng và tự subscribe lại khi kết nối lại, nhưng sự kiện trong khoảng mất kết nối vẫn mất. Spring Data Redis cũng có `KeyExpirationEventMessageListener` (nghe `__keyevent@*__:expired` và phát `RedisKeyExpiredEvent` trong ứng dụng), và tuỳ chọn `enableKeyspaceEvents` trên `@EnableRedisRepositories` có thể tự đặt cấu hình `notify-keyspace-events` khi khởi động: một tác dụng phụ trên server dùng chung mà đội vận hành cần biết.

### 4.3 Xoá cache cục bộ khi giá đổi

Bối cảnh: storefront giữ giá trong Caffeine (L1) 60 giây cho trang chủ; muốn giá mới hiện nhanh hơn 60 giây.

Thiết kế:

1. Giá ở Redis (`price:<sku>`), ghi bởi pricing-service.
2. Mỗi storefront instance đọc giá qua Caffeine với TTL **ngắn** (60 giây): lưới an toàn khi sự kiện mất.
3. Listener nghe `__keyspace@0__:price:*` (cần `notify-keyspace-events K$g`: kênh keyspace, lệnh String và lệnh chung như `DEL`) và xoá mục trong Caffeine.

Khi sự kiện tới, giá mới hiện gần như ngay; khi sự kiện mất (deploy, mất kết nối), giá cũ tồn tại tối đa 60 giây. Đây là trường hợp keyspace notification hợp: sai sót có giới hạn và tự hết.

Một lựa chọn thay thế tốt hơn ở mục 4.6: client-side caching.

### 4.4 Giữ chỗ hết hạn: sorted set thay cho sự kiện expired

Bối cảnh: sửa sự cố "ghế không được giải phóng" và "nhắc tới muộn".

```text
ZADD hold-expiry (now + 480000) show77:A1       # điểm = thời điểm hết hạn giữ chỗ
HSET hold:show77:A1 customer c901 since <now>   # dữ liệu giữ chỗ (không đặt TTL ngắn ở đây)
```

Worker chạy mỗi giây (nhiều instance cũng an toàn):

```java
@Scheduled(fixedDelay = 1000)
void releaseExpiredHolds() {
    long now = System.currentTimeMillis();
    Set<String> due = redis.opsForZSet().rangeByScore("hold-expiry", 0, now, 0, 200);   // tới hạn, tối đa 200
    for (String seat : due) {
        if (redis.opsForZSet().remove("hold-expiry", seat) == 1) {    // chỉ một instance thắng
            seatService.releaseIfStillHeld(seat);                      // database: UPDATE có điều kiện, idempotent
            redis.delete("hold:" + seat);
        }
    }
}
```

So với sự kiện `expired`:

- **Không mất**: hạn nằm trong sorted set; worker deploy lại thì lần quét sau vẫn thấy.
- **Độ trễ có kiểm soát**: tối đa bằng chu kỳ quét (1 giây), không phụ thuộc chu kỳ dọn của Redis.
- **Không chạy trùng**: `ZREM` trả 1 cho đúng một instance.
- **Có dữ liệu**: `hold:show77:A1` vẫn còn khi worker xử lý, biết khách nào đã giữ.

Có thể giữ listener `expired` làm **tín hiệu tăng tốc** (xử lý sớm hơn chu kỳ quét), nhưng việc giải phóng thật luôn đi qua `ZREM` để không làm hai lần. Chi tiết mẫu hàng đợi hẹn giờ ở bài [Sorted set](redis-sorted-sets), mục 4.5.

### 4.5 Cần dữ liệu khi key hết hạn

Bối cảnh: sửa sự cố "nhận expired nhưng không đọc được giá trị".

Sự kiện `expired` chỉ có tên key; giá trị đã bị xoá trước khi sự kiện phát. Nếu vẫn muốn dùng sự kiện, tách **khoá hẹn giờ** khỏi **dữ liệu**:

```text
SET hold:show77:A1:timer 1 EX 480                  # khoá chỉ để hết hạn
HSET hold:show77:A1 customer c901 since <now>       # dữ liệu, không TTL (hoặc TTL dài hơn nhiều)
```

Listener nhận `expired` cho `hold:show77:A1:timer`, đọc `hold:show77:A1`, xử lý, rồi xoá. Mẫu này giải quyết chuyện dữ liệu, nhưng **không** giải quyết chuyện mất sự kiện, nên vẫn cần job quét làm lưới an toàn (dữ liệu không TTL mà không ai xử lý sẽ nằm mãi). Thường mục 4.4 đơn giản hơn.

### 4.6 Client-side caching thay cho tự nghe sự kiện

Bối cảnh: phương án tốt hơn cho mục 4.3.

Từ Redis 6, **client-side caching** (`CLIENT TRACKING`) cho Redis tự theo dõi những key mà một client đã đọc và gửi **thông báo invalidate** cho client đó khi key bị đổi, qua RESP3 (hoặc kênh `__redis__:invalidate` với RESP2). Khác với keyspace notification:

| | Keyspace notification | Client-side caching |
|---|---|---|
| Ai nhận | Mọi subscriber của kênh | Chỉ client đã đọc key đó |
| Cấu hình server | `notify-keyspace-events` (ảnh hưởng mọi lệnh ghi) | Không cần |
| Phạm vi | Theo mẫu tên | Theo key đã đọc (hoặc tiền tố với `BCAST`) |
| Mất kết nối | Mất sự kiện | Client phải xoá toàn bộ cache cục bộ khi kết nối lại |

Lettuce hỗ trợ qua `ClientSideCaching`; Jedis 6 có `CacheConfig` (gói `redis.clients.jedis.csc`) cho client-side caching. Điểm then chốt khi tự làm: khi kết nối tracking bị ngắt, client **phải** xoá toàn bộ cache cục bộ, vì nó có thể đã lỡ thông báo.


### 4.7 Kiểm chứng bằng test

Bối cảnh: kiểm chứng rằng việc quan trọng không phụ thuộc vào sự kiện, và rằng phần dựa vào sự kiện chịu được việc mất sự kiện. Test tích hợp với `redis:8.2`:

```java
@Test
void expiredHoldsAreReleasedEvenWithoutListener() {
    // không đăng ký listener expired nào: mô phỏng listener đang deploy
    holds.hold("show77:A1", "c901", Duration.ofMillis(200));
    await().atMost(Duration.ofSeconds(3)).untilAsserted(() ->
            assertThat(seatRepository.status("show77:A1")).isEqualTo(SeatStatus.AVAILABLE));
}

@Test
void releaseHappensOnceWithManyWorkers() throws Exception {
    holds.hold("show77:A2", "c902", Duration.ofMillis(100));
    Thread.sleep(200);
    var pool = Executors.newFixedThreadPool(4);
    pool.invokeAll(Collections.nCopies(4, () -> { worker.releaseExpiredHolds(); return null; }));
    verify(seatService, times(1)).releaseIfStillHeld("show77:A2");
}

@Test
void localCacheIsBoundedEvenWhenEventIsLost() {
    redis.opsForValue().set("price:1001", "100000");
    assertThat(storefront.price("1001")).isEqualTo(100_000);
    listenerContainer.stop();                                    // mô phỏng mất kết nối Pub/Sub
    redis.opsForValue().set("price:1001", "90000");
    await().atMost(Duration.ofSeconds(65)).untilAsserted(() ->
            assertThat(storefront.price("1001")).isEqualTo(90_000));   // TTL của cache cục bộ
}
```

Test đầu là điểm mấu chốt: giữ chỗ phải được giải phóng **không cần** listener, chỉ nhờ sorted set và worker quét. Test thứ hai khẳng định `ZREM` chỉ cho một worker thắng. Test thứ ba chậm (chờ TTL 60 giây của cache cục bộ) nên chạy trong bộ test tích hợp dài, hoặc cấu hình TTL ngắn cho môi trường test; nó chứng minh rằng mất sự kiện chỉ làm giá cũ tồn tại có giới hạn. Không viết test khẳng định sự kiện `expired` tới trong một số mili giây cụ thể: thời điểm đó phụ thuộc tải của Redis (mục 3.3) và test sẽ chập chờn.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều đến từ việc coi keyspace notification là một luồng sự kiện đáng tin.

### 5.1 Dựa vào expired cho việc phải làm

- **Triệu chứng:** một số giữ chỗ, đơn hết hạn không bao giờ được xử lý, thường quanh lúc deploy hoặc failover.
- **Nguyên nhân:** Pub/Sub không lưu; không có subscriber lúc phát là mất (mục 3.4).
- **Cách phát hiện:** đối soát số bản ghi ở trạng thái "đang giữ" quá hạn trong database.
- **Cách sửa:** sorted set + worker quét (mục 4.4); sự kiện chỉ để tăng tốc.

### 5.2 Coi expired là bộ hẹn giờ chính xác

- **Triệu chứng:** hành động "đúng giờ" xảy ra muộn hàng trăm mili giây, nhiều hơn giờ cao điểm.
- **Nguyên nhân:** sự kiện phát khi key bị xoá, không khi TTL chạm 0 (mục 3.3; đo được trung vị 341 ms với 100.000 key cùng hạn).
- **Cách phát hiện:** so thời điểm sự kiện với hạn.
- **Cách sửa:** worker quét theo thời điểm; nếu cần chính xác hơn, chu kỳ quét ngắn hơn.

### 5.3 Quên bật cấu hình

- **Triệu chứng:** listener subscribe đúng kênh nhưng không nhận gì.
- **Nguyên nhân:** `notify-keyspace-events` mặc định rỗng; hoặc thiếu `K`/`E` (mục 3.1).
- **Cách phát hiện:** `CONFIG GET notify-keyspace-events`.
- **Cách sửa:** đặt trong cấu hình bền, kiểm tra khi service khởi động và cảnh báo nếu thiếu.

### 5.4 Nhiều instance cùng xử lý một sự kiện

- **Triệu chứng:** một hành động bị làm nhiều lần (gửi nhiều email, giải phóng nhiều lần).
- **Nguyên nhân:** Pub/Sub gửi bản sao cho mọi subscriber, không chia việc (mục 3.4).
- **Cách phát hiện:** log cùng sự kiện ở nhiều instance.
- **Cách sửa:** xử lý idempotent; dùng `ZREM` hoặc `SET NX` để chỉ một instance làm.

### 5.5 Cluster chỉ nhận một phần sự kiện

- **Triệu chứng:** listener nhận một tỉ lệ cố định sự kiện, ví dụ khoảng một phần ba trên cluster ba master.
- **Nguyên nhân:** mỗi node chỉ phát sự kiện cho key của mình (mục 3.5).
- **Cách phát hiện:** so số sự kiện với số key thay đổi.
- **Cách sửa:** subscribe mọi master và theo dõi topology; hoặc chọn cơ chế khác.

:::pitfall Bật KEA để nghe một loại sự kiện
`KEA` bật mọi sự kiện cho mọi lệnh ghi, mỗi lệnh thêm một hoặc hai lần `PUBLISH`. Trên Redis lưu lượng cao, CPU tăng rõ dù chỉ một listener cần sự kiện `expired`. Bật đúng chuỗi cần (`Ex`), và vì cấu hình này là của cả server, ghi lại ai đang dùng để không ai tắt nhầm hay bật thêm.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn.

**Khi cần phản ứng với thay đổi hoặc hết hạn:**

| Nhu cầu | Cách |
|---|---|
| Gỡ lỗi, quan sát | Keyspace notification trong thời gian ngắn |
| Xoá cache cục bộ, chấp nhận trễ có giới hạn | Keyspace notification + TTL ngắn, hoặc client-side caching |
| Việc hết hạn phải được làm | Sorted set theo thời điểm + worker quét |
| Sự kiện thay đổi phải tới mọi consumer, không mất | Outbox + Kafka, hoặc Redis Streams |
| Cần giá trị lúc hết hạn | Dữ liệu ở chỗ khác, không dựa vào key đã bị xoá |

**Cấu hình theo nhu cầu:**

| Cần | `notify-keyspace-events` |
|---|---|
| Chỉ hết hạn, theo loại sự kiện | `Ex` |
| Mọi thay đổi của key String và DEL, theo key | `K$g` |
| Bị loại khi thiếu bộ nhớ | `Ee` |
| Gỡ lỗi tạm thời | `KEA` (tắt ngay sau đó) |

**Cây quyết định nhanh:**

```text
Muốn biết khi key thay đổi hoặc hết hạn?
├─ Gỡ lỗi                                   → bật tạm, PSUBSCRIBE, tắt khi xong
├─ Xoá cache cục bộ                         → client-side caching; hoặc notification + TTL ngắn làm lưới
├─ Hành động khi hết hạn (giải phóng, huỷ)   → sorted set + worker quét; notification chỉ tăng tốc
├─ Luồng sự kiện cho nhiều service          → outbox + Kafka / Streams
└─ Dùng notification thì:
     bật đúng loại, idempotent, nhiều instance cùng nhận, mất khi không subscribe,
     expired tới muộn, Cluster phải nghe mọi master
```

## 7. Góc phỏng vấn

Câu hỏi về keyspace notification thường là "làm việc khi key hết hạn" hoặc "invalidate cache cục bộ". Người phỏng vấn muốn thấy bạn biết nó dựa trên Pub/Sub và hệ quả.

:::interview "Muốn giải phóng ghế khi giữ chỗ hết hạn, nghe sự kiện expired của Redis được không?"
**Cấu trúc câu trả lời:**

1. Keyspace notification (mặc định tắt, bật `Ex`) phát qua Pub/Sub: không lưu, listener không subscribe lúc đó (deploy, mất kết nối, failover) là mất sự kiện; nhiều instance cùng nhận một sự kiện.
2. `expired` phát khi Redis xoá key (lazy hoặc chu kỳ dọn), không phải khi TTL chạm 0: tới muộn từ vài chục tới vài trăm mili giây hoặc hơn.
3. Sự kiện không có giá trị của key.
4. Cluster: mỗi node chỉ phát cho key của mình.
5. Cách đúng: sorted set với điểm là thời điểm hết hạn, worker quét định kỳ, `ZREM` để một instance thắng, cập nhật database idempotent; sự kiện chỉ làm tín hiệu tăng tốc.

**Điểm cộng:** số đo độ trễ; tách khoá hẹn giờ khỏi dữ liệu nếu vẫn dùng sự kiện; `KEA` tốn CPU.

**Câu trả lời bị trừ điểm:** "đặt TTL rồi nghe expired là xong".
:::

:::interview "Nhiều instance giữ cache cục bộ, làm sao xoá khi dữ liệu trong Redis đổi?"
**Trả lời:** ba lựa chọn. Một là TTL ngắn cho cache cục bộ, chấp nhận dữ liệu cũ tối đa bằng TTL. Hai là keyspace notification: bật kênh keyspace cho nhóm key, mỗi instance `PSUBSCRIBE` và xoá mục tương ứng; vẫn giữ TTL ngắn làm lưới vì sự kiện có thể mất. Ba là client-side caching (`CLIENT TRACKING`, Redis 6+): Redis tự gửi thông báo invalidate cho đúng client đã đọc key, không cần cấu hình server; khi kết nối tracking bị ngắt, client phải xoá toàn bộ cache cục bộ. Với dữ liệu cần nhất quán chặt, không dùng cache cục bộ.

**Câu trả lời bị trừ điểm:** "Redis tự đồng bộ cache trong JVM".
:::

## Key takeaways

- Keyspace notification phát qua Pub/Sub khi key thay đổi hay hết hạn; mặc định tắt, bật bằng `notify-keyspace-events`.
- Kênh keyspace theo key (message là sự kiện), kênh keyevent theo sự kiện (message là key); message không chứa giá trị.
- `expired` phát khi Redis xoá key, tới muộn từ vài chục tới vài trăm mili giây (đo được trung vị 341 ms với 100.000 key cùng hạn).
- Không có subscriber lúc phát là mất; nhiều instance cùng nhận; Cluster mỗi node chỉ phát cho key của mình.
- Việc phải làm khi hết hạn dùng sorted set và worker quét; xoá cache cục bộ dùng client-side caching hoặc TTL ngắn.
