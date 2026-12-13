---
id: art-spring-realtime-sse-websocket
slug: spring-realtime-sse-websocket
title: "Đẩy dữ liệu realtime trong Spring: polling, Server-Sent Events và WebSocket"
summary: "Chọn đúng giữa polling, SSE (SseEmitter) và WebSocket + STOMP trong Spring Boot 3.x: giải phóng thread Tomcat qua Servlet async, heartbeat, tắt buffer proxy và mở rộng nhiều instance bằng Redis Pub/Sub."
topic: spring
subtopic: "Spring MVC"
level: intermediate
readTimeMin: 19
tags: [sse, websocket, stomp, realtime, sseemitter, push-notification]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-39, q-spring-40]
relatedArticles: [spring-mvc-rest-basics, spring-concurrency-models, redis-pubsub-streams, spring-rest-client]
---

Khách vừa thanh toán xong và đang nhìn màn hình "Đang xử lý" mà trạng thái không tự nhảy thì rất dễ họ bấm F5 hoặc thanh toán lại lần nữa. Làm một endpoint đẩy cập nhật realtime chạy trên local rất nhanh, nhưng lên production sau nginx và 6 pod ứng dụng là lộ ngay hàng loạt lỗi: sự kiện bị dồn cục hàng chục giây, heap tăng đều vì rò rỉ emitter, hay thông báo cứ mất ngẫu nhiên 5 lần trên 6. Bài này mổ xẻ cơ chế SSE (`SseEmitter`), WebSocket/STOMP và cách thiết kế kênh fan-out chạy ổn định trên nhiều instance.

*(Đã phân biệt được Polling, SSE và WebSocket? Bạn có thể lướt nhanh Mục 1 và đi thẳng vào Mục 2 để xem cơ chế Servlet async + bài toán nhiều instance, rồi Mục 3 cho code Spring Boot 3 + Redis Pub/Sub.)*

## 1. Tổng quan: bài toán và bản chất của đẩy dữ liệu realtime

### 1.1 Vấn đề thực tế trên production

**ShopNow** cần ba luồng cập nhật tức thời:
- Trang theo dõi đơn hàng cập nhật liên tục `Đã thanh toán → Đang đóng gói → Đang giao`.
- Màn hình vận hành báo ngay cho nhân viên CSKH khi phát sinh khiếu nại mới.
- Khung chat hỗ trợ trực tiếp giữa khách hàng và nhân viên.

Phiên bản đầu dùng **short polling** — trình duyệt gọi `GET /orders/{id}/status` mỗi 2 giây. Khi 20.000 khách cùng mở trang theo dõi, server hứng **10.000 request/giây** (số liệu minh hoạ) dù hơn 99% số đó trả về "chưa có gì mới". Database chịu tải đọc vô ích trong khi khách vẫn phải chờ độ trễ trung bình 1–2 giây. Polling luôn mắc kẹt: giãn chu kỳ hỏi thì chậm, rút ngắn chu kỳ thì đốt CPU và DB.

### 1.2 Ba kỹ thuật đẩy realtime và mô hình hai nửa

HTTP chuẩn chỉ đi theo chiều client hỏi → server trả lời. Để server chủ động đẩy dữ liệu ngay khi sự kiện xảy ra, có ba kỹ thuật chính:

- **Polling / Long polling:** Client hỏi định kỳ (short polling) hoặc server giữ request mở tới khi có dữ liệu/hết giờ rồi client hỏi lại (long polling).
- **Server-Sent Events (SSE):** Một response HTTP (`Content-Type: text/event-stream`) không bao giờ đóng; server đẩy từng khối sự kiện văn bản **một chiều** xuống client. Trình duyệt có sẵn **`EventSource`** tự kết nối lại kèm header **`Last-Event-ID`** để server biết đã nhận tới đâu.
- **WebSocket:** Mở đầu bằng HTTP handshake (`Upgrade: websocket` → `101 Switching Protocols`), sau đó chuyển sang kết nối TCP **hai chiều** truyền khung dữ liệu (frame) tự do cả hai phía.

```text
Polling:   C --GET--> S   C --GET--> S   (hỏi lặp, lãng phí)
SSE:       C --GET /events--> S
           C <-- event ------ S  ... <-- event -- S  (1 chiều, HTTP)
WebSocket: C --Upgrade--> S (101)
           C <====== frame 2 chiều ======> S
```

**Mô hình tư duy quan trọng nhất cho production:** Mọi tính năng realtime đều gồm **hai nửa tách biệt**:
1. **Nửa kết nối:** trình duyệt đang bám vào pod nào, giữ kết nối mà không đốt thread ra sao, dọn dẹp khi đứt mạng thế nào.
2. **Nửa phân phối (fan-out):** khi sự kiện nghiệp vụ xảy ra ở một pod bất kỳ (hoặc từ Kafka consumer), làm sao đưa nó tới đúng pod đang giữ kết nối của người dùng.

Hầu hết lỗi realtime trên production đều sinh ra vì dev chỉ cài nửa kết nối mà quên mất nửa phân phối.

## 2. Kiến trúc và cơ chế hoạt động

### 2.1 SSE và cách `SseEmitter` giải phóng thread Tomcat

Trong chuẩn SSE, server trả `200 OK` với `Content-Type: text/event-stream` và ghi từng sự kiện ngăn cách bởi dòng trống (dòng bắt đầu bằng `:` là comment dùng làm **heartbeat** giữ kết nối):

```text
id: 42
event: order-status
data: {"orderId":"ORD-1001","status":"PACKING"}

: ping
```

Một câu hỏi rất hay bị hỏi: *"Tomcat mặc định chỉ có 200 thread, vậy giữ 5.000 kết nối SSE có làm cạn thread không?"* Câu trả lời là **không**, vì **`SseEmitter`** của Spring MVC dùng cơ chế **Servlet async** (trên WebFlux là `Flux<ServerSentEvent<T>>`):

```flow
title: SseEmitter giải phóng thread Tomcat nhờ Servlet async
actors: Browser, TomcatThread, Controller, EventSource/Redis
Browser -> TomcatThread: GET /orders/1001/events (Accept: text/event-stream)
TomcatThread -> Controller: stream("1001")
Controller -> Controller: đăng ký SseEmitter vào registry + gửi trạng thái hiện tại
Controller --> TomcatThread: trả về SseEmitter
TomcatThread -> TomcatThread: startAsync(), trả thread về pool | Kết nối TCP mở, chỉ tốn RAM + file descriptor.
note: ... 5 phút sau, kho cập nhật trạng thái đơn ...
EventSource/Redis -> Controller: nhận sự kiện OrderStatusChanged(1001, SHIPPED)
Controller -> Browser: emitter.send(event) | Ghi dữ liệu trên thread của bên phát sự kiện.
```

Một instance Spring MVC nhờ đó giữ được hàng nghìn kết nối SSE đồng thời; giới hạn thực tế chuyển sang RAM, số file descriptor (`ulimit -n`) và timeout của load balancer.

**Thứ tự ưu tiên timeout của `SseEmitter`:** giá trị truyền vào constructor `new SseEmitter(timeoutMs)` → nếu không có thì lấy `spring.mvc.async.request-timeout` → nếu cũng không đặt thì rơi về mặc định container (Tomcat là **30 giây**). Khi hết hạn, Spring đóng kết nối và `EventSource` ở trình duyệt tự nối lại.

### 2.2 WebSocket và giao thức nhắn tin STOMP

WebSocket thuần chỉ vận chuyển frame thô (không có khái niệm phòng chat, topic hay user đích). Để không phải tự phát minh giao thức định tuyến, Spring hỗ trợ **STOMP** (Simple Text Oriented Messaging Protocol) chạy trên WebSocket với ba tiền tố đích rõ ràng:

```text
Client                    Spring (STOMP)                    Broker
CONNECT ----------------> xác thực (Principal từ Security)
SUBSCRIBE /topic/alerts -> đăng ký -----------------------> lưu subscriber
SEND /app/chat.send ----> @MessageMapping("/chat.send")
                          convertAndSend -----------------> /topic/chat.42
MESSAGE /topic/chat.42 <----------------------------------- phát tới client
```

- **`/app/...`**: đi vào method `@MessageMapping` của bạn để xử lý nghiệp vụ.
- **`/topic/...`, `/queue/...`**: đi tới **message broker**. Mặc định là **simple broker** nằm trong RAM của từng pod (chỉ dùng cho 1 instance); nhiều instance phải bật **STOMP broker relay** tới RabbitMQ/ActiveMQ.
- **`/user/...`**: đích cá nhân theo `Principal` gắn lúc handshake (`SimpMessagingTemplate.convertAndSendToUser(...)`).

### 2.3 Bài toán nhiều instance sau Load Balancer (và vì sao sticky session vô dụng)

Khi `order-service` chạy 6 pod sau load balancer, kết nối SSE của khách A nằm ở **pod 2**, còn API cập nhật trạng thái từ kho lại rơi vào **pod 5**. Nếu pod 5 chỉ tìm trong `Map<String, Set<SseEmitter>>` cục bộ của nó, thông báo cho khách A sẽ biến mất — với `n` pod, xác suất mất thông báo xấp xỉ `(n - 1) / n`.

**Sticky session KHÔNG giải quyết được bài toán này**, vì sticky session chỉ đảm bảo request của khách A luôn về pod 2, còn sự kiện đổi trạng thái lại đến từ nhân viên kho, webhook thanh toán hoặc Kafka consumer ở một pod hoàn toàn khác. Giải pháp bắt buộc là một **kênh fan-out dùng chung** (Redis Pub/Sub, Kafka với consumer group riêng cho từng pod, hoặc STOMP broker relay):

```flow
title: Fan-out trạng thái đơn qua Redis Pub/Sub trên nhiều instance
actors: Browser A, Pod 2 (giữ SSE A), Redis Pub/Sub, Pod 5 (nhận webhook)
Browser A -> Pod 2 (giữ SSE A): mở SSE cho đơn ORD-1001 | Registry cục bộ của Pod 2 lưu emitter của A.
Pod 5 (nhận webhook) -> Pod 5 (nhận webhook): cập nhật đơn SHIPPED và commit DB | Chỉ phát sự kiện SAU khi commit (@TransactionalEventListener).
Pod 5 (nhận webhook) -> Redis Pub/Sub: PUBLISH order-status {orderId: 1001, SHIPPED}
Redis Pub/Sub -> Pod 5 (nhận webhook): nhận message, tìm registry -> không có A -> bỏ qua
Redis Pub/Sub -> Pod 2 (giữ SSE A): nhận message, tìm registry -> thấy emitter của A
Pod 2 (giữ SSE A) --> Browser A: emitter.send(order-status: SHIPPED) | Khách nhận cập nhật ngay lập tức.
```

## 3. Triển khai thực tế và kiểm thử

### 3.1 `OrderStreamRegistry`: dọn dẹp chặt và gửi Heartbeat định kỳ

Load balancer và proxy thường cắt kết nối im lặng sau 60 giây (mặc định của AWS ALB và `proxy_read_timeout` của nginx). Registry dưới đây quản lý tập `SseEmitter` theo từng đơn, đăng ký đủ 3 callback dọn dẹp để tránh rò rỉ RAM và gửi comment `: ping` mỗi 20 giây:

```java
@Component
public class OrderStreamRegistry {
    private final Map<String, Set<SseEmitter>> byOrder = new ConcurrentHashMap<>();

    public SseEmitter register(String orderId) {
        SseEmitter emitter = new SseEmitter(Duration.ofMinutes(10).toMillis());
        byOrder.computeIfAbsent(orderId, k -> ConcurrentHashMap.newKeySet()).add(emitter);
        Runnable cleanup = () -> byOrder.computeIfPresent(orderId, (k, set) -> {
            set.remove(emitter);
            return set.isEmpty() ? null : set;
        });
        emitter.onCompletion(cleanup); // Client đóng tab hoặc gọi complete()
        emitter.onTimeout(cleanup);    // Hết 10 phút -> dọn để trình duyệt nối lại
        emitter.onError(e -> cleanup.run());
        return emitter;
    }

    public void publishLocal(String orderId, OrderStatusEvent event) {
        for (SseEmitter emitter : byOrder.getOrDefault(orderId, Set.of())) {
            try {
                emitter.send(SseEmitter.event()
                        .id(event.eventId())
                        .name("order-status")
                        .data(event));
            } catch (IOException | IllegalStateException e) {
                emitter.completeWithError(e); // Client đã ngắt -> kích hoạt cleanup ngay
            }
        }
    }

    @Scheduled(fixedRate = 20_000) // Cần @EnableScheduling; giữ kết nối sống & phát hiện client chết
    public void heartbeat() {
        byOrder.values().forEach(set -> set.forEach(emitter -> {
            try {
                emitter.send(SseEmitter.event().comment("ping"));
            } catch (IOException | IllegalStateException e) {
                emitter.completeWithError(e);
            }
        }));
    }
}
```

### 3.2 Endpoint SSE: kiểm tra quyền, tắt proxy buffering và gửi trạng thái hiện tại

Mỗi khi client kết nối (hoặc tự kết nối lại sau khi rớt mạng/deploy), endpoint phải kiểm tra quyền sở hữu đơn, gắn `X-Accel-Buffering: no` để nginx không gom response, và **gửi ngay trạng thái hiện tại** để client không lỡ chuyển trạng thái trong lúc mất kết nối:

```java
@RestController
public class OrderStreamController {
    private final OrderStreamRegistry registry;
    private final OrderQueryService orders;

    public OrderStreamController(OrderStreamRegistry registry, OrderQueryService orders) {
        this.registry = registry;
        this.orders = orders;
    }

    @GetMapping(path = "/orders/{orderId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @PathVariable String orderId,
            Principal principal,
            HttpServletResponse response) throws IOException {
        OrderView order = orders.findOwnedBy(orderId, principal.getName()); // 404 nếu không phải chủ đơn
        response.setHeader("X-Accel-Buffering", "no"); // Báo nginx đẩy thẳng xuống client, không buffer

        SseEmitter emitter = registry.register(orderId);
        // Gửi trạng thái hiện tại + retry ngẫu nhiên 3-6s tránh bão reconnect khi deploy
        long reconnectMs = ThreadLocalRandom.current().nextLong(3_000, 6_000);
        emitter.send(SseEmitter.event()
                .name("order-status")
                .reconnectTime(reconnectMs)
                .data(order.status()));
        return emitter;
    }
}
```

Lưu ý xác thực ở phía trình duyệt: API `EventSource` chuẩn gửi kèm cookie nhưng **không** cho đặt header `Authorization` tuỳ ý. Nếu hệ thống dùng Bearer token, hãy dùng cookie `HttpOnly` hoặc thư viện SSE dựa trên `fetch` (như `@microsoft/fetch-event-source`) — tuyệt đối không nhét JWT vào query string `?token=...` vì sẽ lọt vào access log của nginx/load balancer.

### 3.3 Fan-out nhiều instance qua Redis Pub/Sub (phát sau commit)

Gắn phát sự kiện vào `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` để chắc chắn không đẩy thông báo cho một transaction bị rollback:

```java
@Configuration
class OrderEventsFanout {
    static final ChannelTopic TOPIC = new ChannelTopic("order-status");

    @Bean
    RedisMessageListenerContainer orderStatusListener(
            RedisConnectionFactory cf,
            OrderStreamRegistry registry,
            ObjectMapper mapper) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(cf);
        container.addMessageListener((message, pattern) -> {
            try {
                var event = mapper.readValue(message.getBody(), OrderStatusEvent.class);
                registry.publishLocal(event.orderId(), event);
            } catch (IOException e) {
                LoggerFactory.getLogger(OrderEventsFanout.class).warn("Sự kiện lỗi định dạng", e);
            }
        }, TOPIC);
        return container;
    }
}

@Service
class OrderStatusPublisher {
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    OrderStatusPublisher(StringRedisTemplate redis, ObjectMapper mapper) {
        this.redis = redis;
        this.mapper = mapper;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onOrderStatusChanged(OrderStatusEvent event) throws JsonProcessingException {
        redis.convertAndSend(OrderEventsFanout.TOPIC.getTopic(), mapper.writeValueAsString(event));
    }
}
```

Redis Pub/Sub không lưu trữ message nên pod đang restart sẽ bỏ lỡ sự kiện trong vài giây — điều này hoàn toàn chấp nhận được ở ShopNow nhờ endpoint SSE đã gửi ngay trạng thái hiện tại mỗi khi client kết nối lại. Nếu nghiệp vụ cấm mất sự kiện (như bảng giá khớp lệnh), hãy đổi sang **Redis Streams** hoặc **Kafka** (mỗi pod một `group.id` riêng).

### 3.4 Giao tiếp hai chiều với WebSocket + STOMP

Cho khung chat CSKH và thông báo hai chiều, cấu hình STOMP với `setAllowedOrigins` chặt chẽ và chuyển sang `enableStompBrokerRelay` (tới RabbitMQ có plugin STOMP) ngay khi chạy trên nhiều pod:

```java
@Configuration
@EnableWebSocketMessageBroker
class StompConfig implements WebSocketMessageBrokerConfigurer {

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOrigins("https://admin.shopnow.vn"); // Chặn CSRF WebSocket từ domain lạ
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
        // 1 instance: simple broker; nhiều instance: đổi sang enableStompBrokerRelay -> RabbitMQ
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[] {10_000, 10_000})
                .setTaskScheduler(stompHeartbeatScheduler());
    }

    @Bean
    ThreadPoolTaskScheduler stompHeartbeatScheduler() {
        return new ThreadPoolTaskScheduler();
    }
}
```

Gửi thông báo tới đúng nhân viên phụ trách và phát cho cả phòng CSKH qua `SimpMessagingTemplate`:

```java
messaging.convertAndSendToUser(c.assigneeUsername(), "/queue/complaints", c.summary());
messaging.convertAndSend("/topic/complaints", c.summary());
```

### 3.5 Kiểm thử luồng SSE và kiểm chứng qua proxy

Kiểm tra nhanh trên terminal với `curl -N` (tắt buffer phía curl) để so sánh gọi trực tiếp vào pod và gọi qua nginx:

```bash
curl -N -H "Accept: text/event-stream" https://api.shopnow.vn/orders/ORD-1001/events
```

Và viết unit test ngắn khoá chặn bug rò rỉ emitter trong `OrderStreamRegistry` (khi `onCompletion` chạy hoặc `send` lỗi, map phải tự xoá sạch):

```java
@Test
void removesOrderEntryWhenLastEmitterCompletes() {
    var registry = new OrderStreamRegistry();
    SseEmitter emitter = registry.register("ORD-1001");

    emitter.complete(); // Mô phỏng client ngắt kết nối

    // Gọi publishLocal sau complete không ném lỗi và không còn giữ tham chiếu emitter
    assertThatCode(() -> registry.publishLocal("ORD-1001", sampleEvent())).doesNotThrowAnyException();
}
```

Trước khi đưa lên production, **bắt buộc test tích hợp với tối thiểu 2 instance** sau nginx/load balancer (mở SSE ở pod A, đẩy webhook ở pod B) — vì lỗi mất sự kiện đa instance không bao giờ lộ khi chạy 1 instance local.

## 4. Bẫy thường gặp và sự cố

### 4.1 Proxy gom response khiến sự kiện SSE tới trễ hoặc dồn cục

- **Triệu chứng:** Chạy local sự kiện nhảy ngay từng dòng; lên staging/production phải chờ 30–60 giây rồi cả chục sự kiện mới bật ra cùng lúc.
- **Nguyên nhân:** Nginx, ingress hoặc CDN mặc định bật `proxy_buffering` và nén gzip, giữ dữ liệu chờ đủ khối buffer rồi mới đẩy xuống trình duyệt.
- **Cách phát hiện:** Chạy `curl -N` thẳng vào IP pod thấy dữ liệu về tức thì, còn gọi qua domain nginx lại đứng im.
- **Cách sửa:** Trả header `X-Accel-Buffering: no`, cấu hình `proxy_buffering off` và tắt gzip cho `text/event-stream` trên nginx; với WebSocket cần thêm `proxy_http_version 1.1`, `Upgrade` và `Connection "upgrade"`.

### 4.2 Rò rỉ `SseEmitter` làm heap tăng dần theo ngày

- **Triệu chứng:** RAM của pod leo thang đều đặn sau vài ngày chạy, số entry trong `OrderStreamRegistry` lớn gấp nhiều lần số người dùng đang online.
- **Nguyên nhân:** Quên đăng ký `onCompletion`/`onTimeout`/`onError`, đặt timeout vô hạn (`0L`) hoặc không gọi `completeWithError(e)` khi `emitter.send()` ném `IOException`.
- **Cách phát hiện:** Gắn Micrometer `Gauge` đếm tổng số emitter đang mở trong registry và đối chiếu với số kết nối TCP đang active; hoặc xem heap dump thấy hàng nghìn `SseEmitter`.
- **Cách sửa:** Luôn đăng ký đủ 3 callback dọn dẹp, đặt timeout hữu hạn (ví dụ 10 phút), bật heartbeat định kỳ để phát hiện sớm kết nối chết và đóng ngay khi `send` lỗi.

### 4.3 Giới hạn 6 kết nối đồng thời mỗi domain trên HTTP/1.1

- **Triệu chứng:** Người dùng mở 6 tab ShopNow thì tab thứ 7 xoay mãi không tải được, kể cả các API REST thường cũng bị treo.
- **Nguyên nhân:** Trình duyệt giới hạn tối đa ~6 kết nối TCP song song tới cùng một domain trên HTTP/1.1; mỗi tab mở một SSE sẽ chiếm trọn suất kết nối.
- **Cách phát hiện:** Mở tab Network trong DevTools thấy request bị kẹt ở trạng thái `Stalled` / `Pending`.
- **Cách sửa:** Bật **HTTP/2** ở load balancer/ingress (ghép nhiều luồng trên 1 kết nối TCP), và gộp mọi loại thông báo của một người dùng vào **một** kết nối SSE duy nhất thay vì mỗi widget mở một luồng.

### 4.4 Mất thông báo ngẫu nhiên trên nhiều instance (và bão reconnect lúc deploy)

- **Triệu chứng:** Khoảng `(n - 1) / n` sự kiện bị mất khi chạy `n` pod; hoặc mỗi đợt rolling deploy làm CPU và số truy vấn DB dựng cột trong vài giây đầu.
- **Nguyên nhân:** Lưu kết nối/simple broker STOMP trong bộ nhớ cục bộ từng pod mà không có kênh fan-out; khi pod tắt, hàng nghìn trình duyệt cùng nối lại đúng một giây và đồng loạt query trạng thái hiện tại từ DB.
- **Cách phát hiện:** Log cho thấy pod phát sự kiện không tìm thấy emitter; biểu đồ RPS vào endpoint `/events` xuất hiện gai nhọn đúng thời điểm deploy.
- **Cách sửa:** Fan-out qua Redis Pub/Sub / Kafka / STOMP broker relay; trả `reconnectTime` ngẫu nhiên để trải đều nhịp nối lại, cache trạng thái hiện tại (Redis/Caffeine) và rolling deploy từng pod.

:::pitfall Đừng phát sự kiện realtime trước khi transaction commit
Nếu bạn gọi `redis.convertAndSend(...)` trực tiếp bên trong method `@Transactional` trước khi commit, có hai rủi ro: client nhận sự kiện rồi gọi ngược API lấy chi tiết đơn nhưng chưa thấy dữ liệu mới, hoặc transaction DB sau đó rollback còn khách đã nhận thông báo "Đã thanh toán". Luôn đẩy qua `@TransactionalEventListener(AFTER_COMMIT)`.
:::

## 5. Trade-off, so sánh và khi nào không dùng

**So sánh ba kỹ thuật đẩy realtime:**

| Tiêu chí | Short Polling | SSE (`SseEmitter`) | WebSocket + STOMP |
|---|---|---|---|
| Chiều dữ liệu | Client hỏi lặp | Một chiều (Server → Client) | Hai chiều toàn phần |
| Độ trễ | Bằng chu kỳ hỏi | Thấp | Thấp |
| Hạ tầng & Proxy | Không cần cấu hình thêm | HTTP chuẩn, chỉ cần tắt proxy buffer | Cần proxy hỗ trợ `Upgrade` (`101`), xác thực handshake |
| Tự kết nối lại | Không cần | Trình duyệt tự làm kèm `Last-Event-ID` | Client phải tự cài đặt |
| Độ phức tạp | Thấp nhất | Thấp – trung bình | Trung bình – cao |
| Trường hợp chuẩn | Cập nhật hiếm, ít user | Trạng thái đơn, thông báo, stream LLM | Chat, soạn thảo cộng tác, game |

**So sánh kênh fan-out cho nhiều instance:**

| Kênh phân phối | Lưu message? | Phù hợp khi |
|---|---|---|
| **Redis Pub/Sub** | Không | Đã có Redis, client luôn nhận lại trạng thái hiện tại khi nối lại |
| **Redis Streams / Kafka** | Có | Cần gửi bù sự kiện bị lỡ (`Last-Event-ID`), lưu lượng lớn |
| **STOMP Broker Relay (RabbitMQ)** | Tuỳ cấu hình | Đang dùng STOMP và cần `/topic`, `/user` xuyên nhiều pod |

**Khi nào KHÔNG cần realtime:**
- Dữ liệu chỉ thay đổi vài lần một ngày (giá sản phẩm, danh mục): tải lúc mở trang hoặc polling thưa là đủ, đừng tốn kết nối dài vô ích.
- Người nhận không mở trình duyệt/ứng dụng (báo đơn giao thành công): SSE/WebSocket đều vô nghĩa khi tab đã đóng; hãy dùng Push Notification (FCM/APNs), email hoặc SMS.

```text
Người nhận có đang mở web/app không?
  ├─ Không -> Push notification / Email / SMS
  └─ Có    -> Client cần gửi dữ liệu liên tục trên cùng kênh?
               ├─ Có    -> WebSocket (+ STOMP nếu nhiều topic/user)
               └─ Không -> Cập nhật thường xuyên, cần trễ thấp?
                            ├─ Có    -> SSE (SseEmitter / Flux)
                            └─ Không -> Polling thưa hoặc tải lúc mở trang
Chạy > 1 instance? -> Bắt buộc có kênh fan-out (Redis / Kafka / Broker relay)
```

## 6. Checklist áp dụng và Review PR

- **Có đang dùng WebSocket cho bài toán chỉ đẩy một chiều không?** Nếu chỉ thông báo, trạng thái đơn hay stream AI, hãy ưu tiên SSE gọn nhẹ hơn.
- **`SseEmitter` đã đăng ký đủ `onCompletion`, `onTimeout`, `onError` và đóng khi `send` lỗi chưa?** Kèm metric gauge đếm số emitter mở.
- **Đã có heartbeat mỗi 15–30s và header `X-Accel-Buffering: no` (tắt gzip cho SSE) chưa?**
- **Endpoint SSE có gửi ngay trạng thái hiện tại và `reconnectTime` ngẫu nhiên khi client nối lại không?**
- **Hệ thống chạy nhiều pod đã có kênh fan-out (Redis/Kafka/STOMP relay) thay vì simple broker / map cục bộ chưa?** Và sự kiện có chỉ phát *sau khi* transaction DB commit không?
- **WebSocket có kiểm tra `setAllowedOrigins` chặt chẽ và xác thực tại bước handshake không?**

## 7. Góc phỏng vấn

:::interview "Đẩy trạng thái đơn hàng realtime tới trình duyệt bằng Spring: chọn polling, SSE hay WebSocket?"
- **Chọn SSE:** Trạng thái đơn chỉ đi một chiều từ server xuống client. SSE chạy trên HTTP chuẩn, đi qua firewall dễ, `EventSource` tự kết nối lại và gửi kèm `Last-Event-ID`. WebSocket chỉ cần cho giao tiếp hai chiều liên tục như chat; polling chỉ hợp khi cập nhật thưa và ít người dùng.
- **Cài đặt trong Spring MVC:** Trả về **`SseEmitter`**; Spring chuyển sang **Servlet async** nên giải phóng ngay thread Tomcat về pool, kết nối chỉ tốn RAM và file descriptor (WebFlux trả `Flux<ServerSentEvent<T>>`).
- **Năm việc bắt buộc cho production:** dọn emitter ở 3 callback (`onCompletion`, `onTimeout`, `onError`) + khi `send` lỗi; gửi heartbeat `: ping` mỗi 15–30s để qua idle timeout 60s của ALB/nginx; tắt proxy buffering (`X-Accel-Buffering: no`); gửi ngay trạng thái hiện tại lúc kết nối; và dùng HTTP/2 hoặc gộp luồng để tránh giới hạn 6 kết nối/domain trên HTTP/1.1.

**Follow-up hay gặp:**
- *"Vì sao `SseEmitter` không chiếm cạn 200 thread Tomcat khi có 5.000 khách theo dõi đơn?"* → Vì ngay khi controller trả `SseEmitter`, Spring gọi `startAsync()` để trả thread về pool; thread chỉ bận tích tắc lúc `emitter.send()` ghi byte ra socket.
- *"Lên staging qua nginx thì sự kiện SSE bị trễ 40 giây mới nổ ra một cục, debug sao?"* → Dùng `curl -N` gọi thẳng vào IP pod so với qua nginx; nguyên nhân là nginx buffering hoặc gzip gom response → thêm `X-Accel-Buffering: no` / `proxy_buffering off` và tắt gzip cho `text/event-stream`.

**Bị trừ điểm:** đề xuất dùng WebSocket cho mọi bài toán realtime một chiều, hoặc quên cơ chế dọn emitter gây memory leak.
:::

:::interview "Chạy 6 instance Spring Boot sau load balancer thì SSE/WebSocket gặp vấn đề gì? Gửi thông báo tới đúng người dùng thế nào?"
- **Bản chất sự cố:** Kết nối của khách A nằm trên pod 2, còn sự kiện cập nhật đơn có thể phát sinh ở pod 5 (từ webhook/API/consumer). Pod 5 không thấy kết nối trong bộ nhớ của nó nên thông báo mất với xác suất khoảng `(n - 1) / n`. Simple broker mặc định của STOMP cũng dính đúng lỗi này.
- **Giải pháp tách hai nửa:** Giữ registry kết nối trong bộ nhớ từng pod, còn **nửa phân phối (fan-out)** đẩy qua kênh chung: **Redis Pub/Sub**, **Kafka** (mỗi pod một consumer group riêng), hoặc **STOMP Broker Relay (RabbitMQ)** cho WebSocket. Mọi pod đều nhận sự kiện, chỉ pod đang giữ kết nối mới gửi xuống client. Luôn phát sự kiện sau khi DB commit (`@TransactionalEventListener`) và test trên tối thiểu 2 pod.

**Follow-up hay gặp:**
- *"Bật sticky session trên load balancer có giải quyết được không?"* → **Không.** Sticky session chỉ ghim các request của khách A vào pod 2, chứ không ép được request cập nhật trạng thái từ nhân viên kho hay webhook thanh toán cũng đi vào pod 2.
- *"Redis Pub/Sub không lưu message, nếu pod 2 đang restart thì mất sự kiện có sao không?"* → Với trạng thái đơn hàng là chấp nhận được miễn là khi trình duyệt tự nối lại sang pod khác, endpoint SSE lập tức gửi trạng thái hiện tại từ DB/cache. Nếu nghiệp vụ tuyệt đối không được mất từng sự kiện trung gian, hãy đổi sang Redis Streams hoặc Kafka.

**Bị trừ điểm:** trả lời "bật sticky session là xong", hoặc giữ simple broker in-memory của STOMP khi chạy nhiều replica.
:::

## Key takeaways

- Chỉ đẩy một chiều từ server xuống (trạng thái đơn, thông báo, stream LLM) hãy dùng SSE; chỉ chọn WebSocket + STOMP khi cần giao tiếp hai chiều liên tục.
- `SseEmitter` dùng Servlet async nên không giữ thread Tomcat khi chờ; luôn dọn emitter ở 3 callback và khi `send` lỗi để tránh rò rỉ bộ nhớ.
- Bắt buộc gửi heartbeat (`: ping` mỗi 15–30s), tắt proxy buffering (`X-Accel-Buffering: no`) và bật HTTP/2 để tránh giới hạn 6 kết nối/domain.
- Chạy nhiều pod sau load balancer bắt buộc có kênh fan-out (Redis Pub/Sub, Kafka, STOMP broker relay); sticky session không giải quyết được.
- Phát sự kiện sau khi transaction commit (`@TransactionalEventListener`), gửi ngay trạng thái hiện tại kèm `retry:` ngẫu nhiên khi client kết nối lại.
