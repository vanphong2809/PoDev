---
id: art-redis-pubsub-streams
slug: redis-pubsub-streams
title: "Redis Pub/Sub và Streams: gửi thông báo, hàng đợi và vì sao message bị mất"
summary: "Pub/Sub gửi rồi quên và output buffer, sharded Pub/Sub, Streams với consumer group, pending list, XACK, XAUTOCLAIM, cắt stream, keyspace notification, và khi nào nên dùng Kafka thay cho Redis."
topic: redis
subtopic: "Messaging"
level: intermediate
readTimeMin: 25
tags: [redis, pubsub, streams, consumer-group, xack, xautoclaim, keyspace-notifications]
updatedAt: 2026-11-13
relatedQuestions: [q-redis-20, q-redis-21, q-redis-22]
relatedArticles: [redis-data-structures, redis-memory-eviction, redis-real-world-problems, kafka-fundamentals, spring-realtime-sse-websocket, redis-lists-sets, redis-keyspace-notifications]
---

Redis có hai cơ chế truyền message trông giống nhau nhưng bảo đảm hoàn toàn khác: Pub/Sub gửi rồi quên, Streams lưu lại và chờ xác nhận. Nhầm hai thứ này là nguồn của nhiều sự cố "thỉnh thoảng thông báo không tới" mà không có dòng log lỗi nào. Bài này giải thích từng cơ chế, cách dùng Streams như một hàng đợi tin cậy với Spring, và ranh giới mà ở đó Kafka là lựa chọn đúng hơn.

## 1. Tổng quan: Pub/Sub và Streams là gì và tại sao cần

Mục này nêu bài toán messaging nội bộ của ShopNow và vị trí của Redis giữa các lựa chọn.

### 1.1 Vấn đề cần giải quyết

Khi một đơn hàng được thanh toán, ShopNow cần: gửi email xác nhận, cộng điểm thành viên, báo cho kho chuẩn bị hàng. Phiên bản đầu dùng Redis Pub/Sub: service đơn hàng `PUBLISH orders:paid {...}`, ba service kia `SUBSCRIBE`. Chạy tốt trong môi trường dev. Trên production, mỗi lần deploy service email (khoảng 40 giây mỗi instance được thay), một số khách không nhận được email xác nhận. Không có lỗi nào trong log của bất kỳ service nào.

Đội chuyển sang List với `LPUSH`/`BRPOP`. Email không còn mất khi deploy, nhưng giờ chỉ **một** service nhận được mỗi message (list là hàng đợi, không phải phát cho nhiều bên), và một worker bị kill giữa lúc gửi email làm mất việc đó.

### 1.2 Pub/Sub và Streams là gì

**Pub/Sub** (publish/subscribe) là cơ chế phát message tới một **channel**; mọi client **đang** subscribe channel đó nhận được ngay. Redis không lưu message: không ai nghe thì message biến mất.

**Stream** là một kiểu dữ liệu (Redis 5.0+) dạng **log chỉ ghi thêm**: mỗi entry có id tăng dần và được **lưu lại** như mọi dữ liệu Redis khác. Nhiều **consumer group** đọc độc lập cùng một stream; trong mỗi group, mỗi entry được giao cho một consumer và nằm trong danh sách chờ xác nhận tới khi consumer gửi `XACK`.

Phép so sánh: Pub/Sub là **loa phát thanh** trong toà nhà, ai đang ở trong phòng thì nghe, ai ra ngoài thì lỡ. Stream là **sổ giao việc** có chữ ký nhận: mỗi phòng ban có một người theo dõi sổ, việc nào giao ra mà chưa có chữ ký "đã xong" thì quản lý thấy và giao lại.

### 1.3 Dùng để làm gì

- **Pub/Sub:** thông báo xoá cache tầng một cho mọi instance, cập nhật trạng thái realtime qua WebSocket, tín hiệu cấu hình thay đổi; những việc mà mất một message thì có cơ chế khác bù (TTL, lần cập nhật sau).
- **Streams:** hàng đợi việc nền cần tin cậy (email, webhook), sự kiện nội bộ nhiều bên tiêu thụ ở quy mô vừa, log hoạt động ngắn hạn.
- **Keyspace notification:** phản ứng khi key bị sửa hoặc hết hạn, với điều kiện chấp nhận mất và trễ.

### 1.4 Vì sao chọn cái nào (và khi nào không)

| Lựa chọn | Lưu message | Nhiều nhóm cùng nhận | Xác nhận, giao lại | Hợp khi |
|---|---|---|---|---|
| Pub/Sub | Không | Có (mọi subscriber đang online) | Không | Tín hiệu realtime, mất được |
| List (`LPUSH`/`BRPOP`) | Có | Không (mỗi phần tử một consumer) | Không có sẵn | Hàng đợi đơn giản, mất việc chấp nhận được |
| Streams | Có, trong RAM | Có (consumer group) | Có (`XACK`, `XAUTOCLAIM`) | Hàng đợi tin cậy, quy mô vừa, đã có Redis |
| Kafka | Có, trên đĩa, giữ lâu | Có | Có (offset) | Thông lượng lớn, giữ lịch sử, đọc lại, nhiều đội |

Khi nào **không** dùng Redis cho messaging: cần giữ sự kiện nhiều ngày để đọc lại hoặc dựng lại trạng thái; khối lượng lớn hơn RAM có thể chứa; sự kiện là xương sống tích hợp giữa nhiều đội với schema có phiên bản. Đó là việc của Kafka (bài `kafka-fundamentals`).

### 1.5 Bài viết này đi qua những gì

- Pub/Sub: vì sao mất message, output buffer, sharded Pub/Sub trong Cluster.
- Streams: cấu trúc, consumer group, pending list, xác nhận và giao lại.
- Keyspace notification và giới hạn của nó.
- Code Spring: producer, consumer có `XACK`, thu hồi message kẹt, dead letter, giám sát lag.
- Sáu sự cố messaging hay gặp.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Channel | Tên kênh Pub/Sub, không phải key | `orders:paid` |
| `PUBLISH` | Phát message, trả về số subscriber đã nhận | `PUBLISH catalog:invalidate 1001` |
| Sharded Pub/Sub | Channel gắn với slot, chỉ phát trong shard sở hữu (7.0+) | `SPUBLISH`, `SSUBSCRIBE` |
| Entry ID | Id của entry trong stream: `<mili giây>-<số thứ tự>` | `1763017201123-0` |
| Consumer group | Nhóm consumer đọc chung một stream, chia nhau entry | `email-service` |
| PEL | Pending entries list: entry đã giao nhưng chưa `XACK` | `XPENDING` |
| `XACK` | Xác nhận đã xử lý xong, gỡ khỏi PEL | `XACK orders:events email-service <id>` |
| `XAUTOCLAIM` | Chuyển entry đã chờ quá lâu sang consumer khác (6.2+) | Thu hồi việc của consumer đã chết |
| Delivery count | Số lần một entry đã được giao | Phát hiện poison message |
| `MAXLEN ~` | Cắt stream xấp xỉ theo số entry khi thêm | `XADD k MAXLEN ~ 100000 * ...` |

Mô hình tư duy: Pub/Sub là **luồng**, không phải dữ liệu; Stream là **dữ liệu**, có vị trí đọc riêng cho từng group. Câu hỏi "consumer offline 5 phút thì sao?" có câu trả lời ngược nhau: Pub/Sub mất 5 phút message, Stream đọc tiếp từ chỗ dừng.

## 3. Cơ chế hoạt động

Mục này đi qua Pub/Sub trước, rồi tới Streams và consumer group.

### 3.1 Pub/Sub: gửi rồi quên

Các bước khi service đơn hàng gọi `PUBLISH orders:paid {...}`:

1. Redis tra danh sách client đang subscribe `orders:paid` (và client subscribe theo mẫu như `orders:*`).
2. Với mỗi client, ghi message vào **output buffer** của client đó.
3. Trả về số client đã nhận. Nếu là `0`, message không được lưu ở đâu cả.
4. Không có xác nhận từ subscriber, không có giao lại.

Kết nối đã `SUBSCRIBE` chuyển sang chế độ chỉ nhận message (với RESP2 không gửi được lệnh thường trên kết nối đó), nên thư viện client dùng kết nối riêng cho Pub/Sub. Sơ đồ dưới cho thấy message mất trong lúc deploy:

```flow
title: Pub/Sub: subscriber đang khởi động lại thì message bị mất
actors: Service đơn hàng, Redis, Email (instance cũ), Email (instance mới)
Service đơn hàng -> Redis: PUBLISH orders:paid đơn-1001 | Trả về 1: instance cũ đang nghe.
Redis --> Email (instance cũ): đơn-1001 | Gửi email bình thường.
Email (instance cũ) -x Redis: tắt khi deploy, kết nối đóng | Instance mới chưa subscribe xong.
Service đơn hàng -> Redis: PUBLISH orders:paid đơn-1002 | Trả về 0: không ai nghe.
note Redis: Redis không lưu message: đơn-1002 biến mất, không lỗi, không log
Email (instance mới) -> Redis: SUBSCRIBE orders:paid | Khởi động xong sau 40 giây.
Service đơn hàng -> Redis: PUBLISH orders:paid đơn-1003 | Trả về 1.
Redis --> Email (instance mới): đơn-1003 | Đơn 1002 không bao giờ có email.
```

Giá trị trả về của `PUBLISH` là tín hiệu duy nhất bên phát có: ghi log khi nó bằng 0 giúp phát hiện, nhưng không cứu được message.

**Hệ quả thực tế:** chỉ dùng Pub/Sub khi mất message không gây hại hoặc có cơ chế bù (TTL ngắn của cache tầng một, client tự tải lại trạng thái khi kết nối lại).

### 3.2 Subscriber chậm và output buffer

Nếu subscriber đọc chậm hơn tốc độ phát, message dồn trong output buffer của nó **trên Redis**. Tham số mặc định `client-output-buffer-limit pubsub 32mb 8mb 60` nghĩa là: buffer vượt 32 MB thì ngắt kết nối ngay; vượt 8 MB liên tục trong 60 giây cũng ngắt. Khi bị ngắt, subscriber mất toàn bộ message trong buffer và mọi message phát ra trước khi nó kết nối lại.

Điều này bảo vệ Redis khỏi hết bộ nhớ vì một client chậm, nhưng biến "subscriber chậm" thành "subscriber mất message". Với giới hạn bằng `0` (không giới hạn), một subscriber treo có thể làm Redis ăn hết bộ nhớ.

**Hệ quả thực tế:** subscriber phải đọc nhanh và chuyển việc nặng sang thread khác; theo dõi `CLIENT LIST` (cột `omem`) và log ngắt kết nối vì vượt buffer.

### 3.3 Pub/Sub trong Redis Cluster

Trong Cluster, `PUBLISH` thường được **phát tới mọi node** qua cluster bus để subscriber kết nối ở node nào cũng nhận được. Với cluster lớn và lưu lượng Pub/Sub cao, cluster bus thành nút cổ chai. Redis 7.0 thêm **sharded Pub/Sub** (`SPUBLISH`, `SSUBSCRIBE`): channel được băm vào slot như key, message chỉ đi trong shard sở hữu slot đó (master và replica của nó), không lan cả cluster.

**Hệ quả thực tế:** trên Cluster có lưu lượng Pub/Sub đáng kể, dùng sharded Pub/Sub; subscriber phải kết nối tới đúng shard (client hỗ trợ cluster tự lo).

### 3.4 Streams: log chỉ ghi thêm

Một stream là chuỗi entry, mỗi entry gồm id và một tập field–value:

1. `XADD orders:events * type PAID orderId 1001` thêm entry; `*` để Redis sinh id dạng `<thời điểm mili giây>-<số thứ tự>`, luôn tăng dần.
2. Bên trong, entry được lưu thành các khối listpack sắp theo id trong một radix tree: thêm vào cuối O(1), tìm theo id O(log N).
3. Đọc theo khoảng: `XRANGE orders:events - +`; đọc entry mới hơn một id: `XREAD COUNT 10 BLOCK 5000 STREAMS orders:events $` (chờ tối đa 5 giây nếu chưa có).
4. Stream không tự xoá entry. Cắt bằng `XADD ... MAXLEN ~ 100000` (giữ khoảng 100.000 entry mới nhất; `~` cho phép Redis cắt theo khối listpack nên rẻ hơn nhiều so với cắt chính xác) hoặc `XTRIM ... MINID <id>` (bỏ entry cũ hơn một thời điểm, 6.2+).

**Hệ quả thực tế:** stream nằm trong RAM; luôn cắt theo độ dài hoặc thời gian, nếu không nó là một big key lớn dần mãi.

### 3.5 Consumer group: chia việc, xác nhận, giao lại

Consumer group biến stream thành hàng đợi tin cậy cho nhiều consumer:

1. `XGROUP CREATE orders:events email-service $ MKSTREAM` tạo group, bắt đầu đọc từ entry mới (`$`) hoặc từ đầu (`0`).
2. Mỗi consumer gọi `XREADGROUP GROUP email-service email-1 COUNT 10 BLOCK 5000 STREAMS orders:events >`. Ký hiệu `>` nghĩa là "entry chưa giao cho ai trong group". Redis giao entry, tăng `last-delivered-id` của group, và thêm entry vào **PEL** kèm tên consumer, thời điểm giao, số lần giao.
3. Xử lý xong, consumer gửi `XACK`; entry rời PEL.
4. Consumer chết trước khi `XACK`: entry nằm trong PEL, gắn với consumer đã chết. Không ai tự động giao lại; một consumer khác (hoặc job) gọi `XAUTOCLAIM` để nhận các entry đã chờ quá một khoảng thời gian.
5. Consumer khởi động lại với **cùng tên** có thể đọc lại PEL của chính nó bằng `XREADGROUP ... STREAMS orders:events 0` (id `0` thay vì `>`).

Sơ đồ dưới cho thấy entry được cứu sau khi consumer chết:

```flow
title: Consumer group: consumer chết trước XACK, entry được XAUTOCLAIM giao lại
actors: Service đơn hàng, Redis stream, Email-1, Email-2
Service đơn hàng -> Redis stream: XADD orders:events * type PAID orderId 1002 | Entry được lưu.
Email-1 -> Redis stream: XREADGROUP GROUP email-service email-1 ... > | Nhận entry 1002.
Redis stream -> Redis stream: ghi vào PEL: 1002 thuộc email-1, giao 1 lần
Email-1 -x Email-1: bị kill khi đang gửi email | Không kịp XACK.
note Redis stream: Entry vẫn nằm trong PEL, không mất
Email-2 -> Redis stream: XAUTOCLAIM orders:events email-service email-2 300000 0-0 | Nhận entry chờ quá 5 phút.
Redis stream --> Email-2: entry 1002, số lần giao = 2 | Chuyển quyền sở hữu sang email-2.
Email-2 -> Redis stream: gửi email xong, XACK orders:events email-service 1002 | Entry rời PEL.
note: Giao ít nhất một lần: email-1 có thể đã gửi trước khi chết, nên consumer phải idempotent
```

Ba hệ quả của mô hình này:

- **Ít nhất một lần (at-least-once):** entry có thể được xử lý hai lần (consumer gửi email xong nhưng chết trước `XACK`). Consumer phải idempotent (lưu id entry đã xử lý, bài 2.3).
- **Thứ tự:** trong một group nhiều consumer, các entry được xử lý song song nên không giữ thứ tự toàn cục; entry được giao lại còn đến muộn hơn entry sau nó. Cần thứ tự theo đơn hàng thì chia stream theo khoá (nhiều stream) hoặc một consumer mỗi stream.
- **PEL cũng tốn bộ nhớ:** entry không bao giờ được `XACK` (consumer lỗi lặp lại) làm PEL lớn dần, và `XPENDING` cho thấy số đó.

**Hệ quả thực tế:** Streams cho bạn đủ khối xây dựng của hàng đợi tin cậy, nhưng việc thu hồi entry kẹt, dead letter và idempotency là phần bạn phải tự viết.

### 3.6 Keyspace notification

Redis có thể phát sự kiện Pub/Sub khi key thay đổi, bật bằng `notify-keyspace-events` (mặc định rỗng, tắt). Ví dụ `notify-keyspace-events Ex` phát sự kiện tới channel `__keyevent@0__:expired` khi key hết hạn. Hai giới hạn quan trọng:

- Đây vẫn là Pub/Sub: subscriber offline thì mất sự kiện.
- Sự kiện `expired` phát ra khi key **thực sự bị xoá** (lazy hoặc chu kỳ nền, bài 1.1), không đúng thời điểm TTL kết thúc. Với nhiều key, độ trễ có thể vài giây hoặc hơn.

**Hệ quả thực tế:** không dùng sự kiện `expired` cho nghiệp vụ cần đúng giờ hoặc không được bỏ sót (huỷ đơn quá hạn thanh toán); dùng sorted set làm hàng đợi hẹn giờ (bài 3.4).

### 3.7 Độ bền của stream

Stream là dữ liệu Redis bình thường: bền theo cấu hình persistence (bài 2.4) và được replicate bất đồng bộ (bài 3.1). Entry đã `XADD` và trả id cho producer vẫn có thể mất nếu master chết trước khi replicate hoặc fsync. Trạng thái consumer group (id đã giao, PEL) cũng được replicate, nên sau failover, consumer có thể nhận lại vài entry đã xử lý hoặc thấy PEL hơi lệch.

**Hệ quả thực tế:** Streams trên Redis có persistence `everysec` và replica là "đủ tin cậy" cho email, webhook; không đủ cho sự kiện tài chính là nguồn sự thật.

## 4. Sử dụng trong thực tế

Mục này dựng hàng đợi sự kiện đơn hàng của ShopNow bằng Redis Streams và Spring Data Redis, kèm các phần vận hành mà Streams không tự làm.

### 4.1 Producer: thêm sự kiện và cắt stream

Service đơn hàng thêm sự kiện sau khi transaction commit (dùng `@TransactionalEventListener(phase = AFTER_COMMIT)` như bài 2.2, hoặc outbox nếu không được mất):

```java
@Component
public class OrderEventPublisher {
    private static final String STREAM = "orders:events";
    private final StringRedisTemplate redis;

    public OrderEventPublisher(StringRedisTemplate redis) { this.redis = redis; }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void on(OrderPaid event) {
        RecordId id = redis.opsForStream().add(StreamRecords.newRecord()
            .in(STREAM)
            .ofMap(Map.of("type", "PAID",
                          "orderId", Long.toString(event.orderId()),
                          "customerId", Long.toString(event.customerId()))));
        log.debug("orders:events {}", id);
    }

    @Scheduled(fixedDelay = 60_000)
    public void trim() {
        redis.opsForStream().trim(STREAM, 200_000, true);   // XTRIM MAXLEN ~ 200000
    }
}
```

Điểm quyết định: entry chỉ chứa id và loại sự kiện, không chứa cả đơn hàng, để stream nhỏ và consumer tự đọc dữ liệu mới nhất từ database. Giữ khoảng 200.000 entry (với 50.000 đơn mỗi ngày là vài ngày) đủ để consumer chết lâu vẫn đọc tiếp được; cắt xấp xỉ (`true`) rẻ hơn cắt chính xác. Lưu ý: cắt bỏ cả entry **chưa được `XACK`** nếu chúng quá cũ, nên ngưỡng cắt phải lớn hơn nhiều mức tồn đọng tối đa bạn chấp nhận.

### 4.2 Consumer với Spring: xác nhận thủ công

`StreamMessageListenerContainer` của Spring Data Redis lo vòng lặp `XREADGROUP`. Để ý `receive` (không `receiveAutoAck`): `XACK` chỉ được gửi sau khi xử lý thành công.

```java
@Configuration
public class EmailConsumerConfig {
    @Bean(initMethod = "start", destroyMethod = "stop")
    StreamMessageListenerContainer<String, MapRecord<String, String, String>> emailContainer(
            RedisConnectionFactory factory, StringRedisTemplate redis, OrderEmailHandler handler,
            @Value("${HOSTNAME:local}") String instance) {
        try {
            redis.opsForStream().createGroup("orders:events", ReadOffset.latest(), "email-service");
        } catch (RedisSystemException e) { /* BUSYGROUP: group đã tồn tại */ }

        var options = StreamMessageListenerContainerOptions.builder()
            .pollTimeout(Duration.ofSeconds(2))
            .batchSize(20)
            .build();
        var container = StreamMessageListenerContainer.create(factory, options);
        container.receive(Consumer.from("email-service", "email-" + instance),
            StreamOffset.create("orders:events", ReadOffset.lastConsumed()),
            record -> {
                handler.handle(record);                                       // idempotent theo record.getId()
                redis.opsForStream().acknowledge("email-service", record);    // XACK sau khi xong
            });
        return container;
    }
}
```

Các quyết định: tên consumer gắn với tên instance (`HOSTNAME` của pod) để biết entry kẹt thuộc ai; `createGroup` với `ReadOffset.latest()` nghĩa là group mới chỉ nhận sự kiện từ bây giờ (dùng `ReadOffset.from("0")` nếu cần xử lý lịch sử); `MKSTREAM` không có trong overload này nên stream phải tồn tại trước (producer đã `XADD`, hoặc tạo trước bằng `redis-cli XGROUP CREATE ... MKSTREAM`). Handler ném exception thì entry không được `XACK` và nằm lại PEL.

### 4.3 Thu hồi entry kẹt

Entry trong PEL của consumer đã chết hoặc của lần xử lý lỗi cần được nhận lại. ShopNow chạy job mỗi phút, mỗi lần nhận tối đa 100 entry chờ quá 5 phút:

```bash
# Xem tổng quan: số pending, id nhỏ nhất/lớn nhất, phân bố theo consumer
XPENDING orders:events email-service
1) (integer) 37
2) "1763017201123-0"
3) "1763017899012-0"
4) 1) 1) "email-email-7f9c"
      2) "37"

# Nhận entry chờ quá 300000 ms về consumer "email-reclaimer"
XAUTOCLAIM orders:events email-service email-reclaimer 300000 0-0 COUNT 100
1) "0-0"                         # cursor tiếp theo; 0-0 là đã duyệt hết
2) 1) 1) "1763017201123-0"
      2) 1) "type" 2) "PAID" 3) "orderId" 4) "1002"
3) (empty array)                 # (7.0+) id đã bị xoá khỏi stream nhưng còn trong PEL
```

Job Java gọi lệnh tương tự (qua Lettuce `xautoclaim` hoặc `opsForStream().claim(...)` với danh sách id từ `XPENDING`), xử lý từng entry bằng cùng handler, rồi `XACK`. Danh sách thứ ba (Redis 7.0+) là những entry đã bị cắt khỏi stream trong lúc còn pending: Redis tự gỡ chúng khỏi PEL, và đó là dấu hiệu ngưỡng cắt ở mục 4.1 quá thấp.

### 4.4 Dead letter cho poison message

Một entry làm handler lỗi lần nào cũng lỗi (dữ liệu hỏng, đơn bị xoá) sẽ được thu hồi và giao lại mãi. Dùng **số lần giao** để dừng vòng lặp:

```java
void reclaim(PendingMessage pending, MapRecord<String, String, String> record) {
    if (pending.getTotalDeliveryCount() >= 5) {
        redis.opsForStream().add(StreamRecords.newRecord().in("orders:events:dead")
            .ofMap(Map.of("sourceId", record.getId().getValue(),
                          "payload", record.getValue().toString(),
                          "reason", "delivered 5 times")));
        redis.opsForStream().acknowledge("email-service", record);   // gỡ khỏi PEL của group chính
        alerts.notify("Poison message " + record.getId());
        return;
    }
    handler.handle(record);
    redis.opsForStream().acknowledge("email-service", record);
}
```

`PendingMessage` lấy từ `opsForStream().pending(...)` có `getTotalDeliveryCount()`. Stream dead letter có TTL hoặc cắt riêng, và có một trang quản trị nhỏ để xem, sửa dữ liệu, rồi đẩy lại vào stream chính.

### 4.5 Giám sát lag và tồn đọng

Ba con số cho mỗi group:

```bash
XINFO GROUPS orders:events
1)  1) "name"            2) "email-service"
    3) "consumers"       4) (integer) 3
    5) "pending"         6) (integer) 37       # trong PEL
    7) "last-delivered-id" 8) "1763017899012-0"
    9) "entries-read"   10) (integer) 1822041   # 7.0+
   11) "lag"            12) (integer) 152       # 7.0+: số entry chưa giao cho group
XLEN orders:events
MEMORY USAGE orders:events
```

Cảnh báo ở ShopNow: `lag` của `email-service` lớn hơn 5.000 trong 5 phút (consumer không theo kịp), `pending` tăng liên tục (xử lý lỗi hoặc thu hồi không chạy), `MEMORY USAGE` của stream vượt 500 MB (cắt không hoạt động). Từ Redis 7.0, `XINFO STREAM` cũng cho `entries-added` và `max-deleted-entry-id` để biết tốc độ ghi và vị trí cắt.

### 4.6 Pub/Sub ở đúng chỗ của nó

ShopNow vẫn dùng Pub/Sub cho đúng hai việc: thông báo xoá cache tầng một (bài 2.2) và đẩy trạng thái đơn hàng realtime tới WebSocket. Cả hai chấp nhận mất message vì có lưới an toàn: cache tầng một có TTL 10 giây; trình duyệt tải lại trạng thái đơn hàng qua REST khi kết nối WebSocket được nối lại. Code phát kiểm tra số người nhận để có metric:

```java
Long receivers = redis.convertAndSend("orders:status:" + orderId, status.name());
if (receivers == null || receivers == 0) metrics.counter("pubsub.no_receiver").increment();
```

Metric `pubsub.no_receiver` tăng đột biến trong giờ cao điểm là dấu hiệu subscriber đang bị ngắt (output buffer) hoặc chưa khởi động xong.

### 4.7 Giữ thứ tự theo đơn hàng

Service kho cần nhận `PAID` trước `CANCELLED` của cùng một đơn; với ba consumer trong một group, hai sự kiện của cùng đơn có thể được xử lý song song và đảo thứ tự, nhất là khi sự kiện đầu bị lỗi và được thu hồi sau. ShopNow chia sự kiện ra 8 stream theo `orderId`:

```java
String stream = "orders:events:" + Math.floorMod(Long.hashCode(orderId), 8);   // orders:events:0 .. 7
```

Mỗi stream chỉ có **một** consumer đang hoạt động trong group `inventory-service` tại một thời điểm (8 instance, mỗi instance nhận một stream; khi instance chết, instance khác tiếp quản stream đó qua một khoá có thời hạn). Sự kiện của cùng đơn luôn vào cùng stream và được xử lý tuần tự. Cái giá: song song tối đa bằng số stream, và việc phân công stream cho instance là phần bạn tự viết; đây chính là thứ Kafka làm sẵn với partition và consumer group (`kafka-partitioning-ordering`). Khi bài toán thứ tự trở nên quan trọng như vậy, đó là tín hiệu nên cân nhắc Kafka.

### 4.8 Test consumer chết giữa chừng

Test tích hợp trên Redis thật kiểm chứng ba bảo đảm: không mất, có giao lại, không xử lý trùng tác dụng phụ.

```java
@Test
void entry_is_redelivered_after_consumer_dies_and_handled_once() {
    redis.opsForStream().createGroup("orders:events", ReadOffset.from("0"), "email-service");
    RecordId id = publisher.publishPaid(1002L);

    // consumer A nhận nhưng "chết" trước XACK
    List<MapRecord<String, Object, Object>> got = redis.opsForStream().read(
        Consumer.from("email-service", "email-a"), StreamOffset.create("orders:events", ReadOffset.lastConsumed()));
    assertThat(got).extracting(MapRecord::getId).containsExactly(id);
    emailSender.simulateSent(1002L);                 // A đã gửi email rồi mới chết

    reclaimJob.reclaimOlderThan(Duration.ZERO);      // B thu hồi và xử lý

    assertThat(redis.opsForStream().pending("orders:events", "email-service").getTotalPendingMessages()).isZero();
    assertThat(emailSender.sentCount(1002L)).isEqualTo(1);   // idempotent: không gửi lần hai
}
```

Test này phát hiện ba lỗi hay gặp: quên `XACK` sau khi thu hồi (pending khác 0), handler không idempotent (email gửi hai lần), và job thu hồi dùng sai tên group. Chạy nó trong CI cùng Testcontainers như các bài trước. Thêm một biến thể cho poison message: handler luôn ném exception, gọi job thu hồi năm lần, rồi xác nhận entry nằm trong `orders:events:dead` và PEL của group chính đã rỗng, đồng thời cảnh báo poison message đã được gửi đi.

## 5. Bẫy thường gặp và sự cố

### 5.1 Email xác nhận mất khi deploy

- **Triệu chứng:** một phần nhỏ khách không nhận email, tập trung trong các khung giờ deploy; không có log lỗi.
- **Nguyên nhân:** dùng Pub/Sub cho việc phải làm; message phát khi không có subscriber biến mất.
- **Phát hiện:** `PUBLISH` trả 0 (nếu có log); đối chiếu đơn đã thanh toán với email đã gửi.
- **Khắc phục:** gửi bù email từ dữ liệu database.
- **Phòng ngừa:** việc không được mất dùng Streams với consumer group (hoặc Kafka); Pub/Sub chỉ cho tín hiệu mất được.

### 5.2 Subscriber chậm bị ngắt kết nối

- **Triệu chứng:** service WebSocket thỉnh thoảng ngừng nhận cập nhật vài giây; log Redis có dòng đóng client vì vượt giới hạn output buffer lớp pubsub.
- **Nguyên nhân:** subscriber xử lý message ngay trên thread nhận (ghi database), đọc chậm hơn tốc độ phát giờ cao điểm.
- **Phát hiện:** `CLIENT LIST` thấy `omem` của client subscriber tăng; log Redis.
- **Khắc phục:** chuyển xử lý sang thread pool, thread nhận chỉ đẩy vào hàng đợi trong bộ nhớ.
- **Phòng ngừa:** đo độ trễ xử lý của subscriber; dùng sharded Pub/Sub và chia channel nếu lưu lượng lớn.

### 5.3 Stream không cắt làm đầy bộ nhớ

- **Triệu chứng:** bộ nhớ Redis tăng đều 1 GB mỗi tuần; `--bigkeys` chỉ ra `orders:events` hàng chục triệu entry.
- **Nguyên nhân:** `XADD` không `MAXLEN` và không có job `XTRIM`.
- **Phát hiện:** `XLEN`, `MEMORY USAGE orders:events`.
- **Khắc phục:** `XTRIM orders:events MAXLEN ~ 200000` (cắt xấp xỉ để không chặn lâu; với hàng chục triệu entry, cắt theo nhiều bước giảm dần).
- **Phòng ngừa:** mọi stream có chính sách cắt và cảnh báo `MEMORY USAGE`.

### 5.4 PEL lớn dần mãi

- **Triệu chứng:** `XPENDING` báo hàng trăm nghìn entry; một số khách không nhận email dù stream có sự kiện.
- **Nguyên nhân:** consumer dùng tên ngẫu nhiên mỗi lần khởi động; entry của tên cũ không ai thu hồi; không có job `XAUTOCLAIM`.
- **Phát hiện:** `XINFO CONSUMERS orders:events email-service` thấy hàng trăm consumer với `idle` rất lớn.
- **Khắc phục:** chạy `XAUTOCLAIM` để xử lý tồn đọng; `XGROUP DELCONSUMER` các tên cũ sau khi PEL của chúng rỗng.
- **Phòng ngừa:** tên consumer ổn định theo instance, job thu hồi chạy định kỳ, cảnh báo `pending`.

### 5.5 Poison message giao lại vô hạn

- **Triệu chứng:** log lỗi lặp lại cùng một entry mỗi phút trong nhiều ngày; CPU consumer tăng.
- **Nguyên nhân:** handler luôn lỗi với một entry, job thu hồi giao lại không giới hạn.
- **Phát hiện:** delivery count trong `XPENDING ... - + 10` rất lớn.
- **Khắc phục:** `XACK` thủ công và ghi lại entry để xử lý tay.
- **Phòng ngừa:** dead letter sau N lần giao (mục 4.4).

### 5.6 Huỷ đơn quá hạn bằng sự kiện `expired` bị trễ và sót

- **Triệu chứng:** đơn chưa thanh toán đáng lẽ huỷ sau 15 phút nhưng có đơn bị huỷ sau 20 phút, có đơn không bao giờ bị huỷ.
- **Nguyên nhân:** dựa vào keyspace notification `expired`: sự kiện phát khi key thực sự bị xoá (trễ) và mất khi subscriber offline.
- **Phát hiện:** so sánh thời điểm tạo đơn, TTL và thời điểm huỷ; đơn sót trùng thời điểm deploy.
- **Khắc phục:** job quét database tìm đơn quá hạn và huỷ.
- **Phòng ngừa:** hàng đợi hẹn giờ bằng sorted set hoặc job quét database làm nguồn chính (bài 3.4).

## 6. Trade-off, so sánh và khi nào không dùng

| Tiêu chí | Pub/Sub | Redis Streams | Kafka |
|---|---|---|---|
| Bảo đảm giao | Nhiều nhất một lần | Ít nhất một lần (tự quản PEL) | Ít nhất một lần, exactly-once có điều kiện |
| Lưu trữ | Không | RAM, cắt theo độ dài/thời gian | Đĩa, giữ ngày hoặc tuần |
| Đọc lại lịch sử | Không | Có, trong phạm vi chưa cắt | Có, theo offset |
| Thông lượng | Rất cao | Cao, giới hạn bởi một shard mỗi stream | Rất cao, mở rộng theo partition |
| Vận hành | Không thêm gì | Tự viết thu hồi, dead letter | Cụm riêng, nhiều công cụ |

Cây quyết định: tín hiệu realtime mất được → Pub/Sub. Hàng đợi việc nền tin cậy, lưu lượng vừa, đã có Redis → Streams. Sự kiện giữa nhiều đội, cần giữ lâu, đọc lại, thông lượng lớn → Kafka.

## 7. Góc phỏng vấn

:::interview "Pub/Sub khác Streams thế nào? Vì sao thông báo qua Pub/Sub có thể bị mất?"
Pub/Sub không lưu message: chỉ client đang subscribe nhận được, không có xác nhận hay giao lại. Mất khi subscriber đang khởi động lại, mất kết nối, hoặc bị Redis ngắt vì vượt `client-output-buffer-limit pubsub`. Streams lưu entry trong RAM, consumer group chia việc, entry nằm trong pending list tới khi `XACK`, consumer chết thì `XAUTOCLAIM` giao lại; bảo đảm ít nhất một lần nên consumer phải idempotent.
:::

:::interview "Consumer group của Redis Streams: `XACK`, pending list, xử lý message bị kẹt thế nào?"
`XREADGROUP ... >` giao entry chưa giao cho ai và ghi vào PEL kèm consumer, thời điểm, số lần giao. Xử lý xong thì `XACK`. Entry của consumer đã chết nằm trong PEL; job định kỳ dùng `XAUTOCLAIM` với ngưỡng thời gian chờ để nhận lại. Entry giao quá N lần chuyển sang stream dead letter rồi `XACK`. Theo dõi `XINFO GROUPS` (`pending`, `lag` từ 7.0), dùng tên consumer ổn định, và cắt stream với ngưỡng lớn hơn mức tồn đọng tối đa.
:::

:::interview "Hàng đợi bằng Redis (List, Streams) hay Kafka: khi nào chọn cái nào?"
List cho hàng đợi đơn giản chấp nhận mất việc khi worker chết. Streams khi đã có Redis, cần ít nhất một lần, nhiều nhóm tiêu thụ, lưu lượng vừa và dữ liệu vừa RAM; bạn tự viết thu hồi và dead letter. Kafka khi cần giữ sự kiện lâu, đọc lại, thông lượng lớn mở rộng theo partition, nhiều đội tích hợp qua sự kiện. Điểm trừ: chọn Pub/Sub cho việc không được mất.
:::

## Key takeaways

- Pub/Sub không lưu message: subscriber offline hoặc bị ngắt vì output buffer là mất, không có lỗi.
- Streams lưu entry, consumer group chia việc, PEL giữ entry tới khi `XACK`; bảo đảm ít nhất một lần.
- Tự viết phần Streams không làm sẵn: thu hồi bằng `XAUTOCLAIM`, dead letter theo số lần giao, consumer idempotent.
- Luôn cắt stream (`MAXLEN ~`, `MINID`) và giám sát `pending`, `lag`, bộ nhớ.
- Sự kiện `expired` trễ và có thể mất; giữ lâu, đọc lại, thông lượng lớn thì dùng Kafka.
