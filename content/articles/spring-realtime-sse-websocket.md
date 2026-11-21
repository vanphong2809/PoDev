---
id: art-spring-realtime-sse-websocket
slug: spring-realtime-sse-websocket
title: "Đẩy dữ liệu realtime trong Spring: polling, Server-Sent Events và WebSocket"
summary: "Chọn giữa polling, SSE và WebSocket để đẩy cập nhật tới trình duyệt; cài đặt bằng SseEmitter và STOMP trong Spring, gửi tới đúng người dùng và chạy được trên nhiều instance sau load balancer."
topic: spring
subtopic: "Spring MVC"
level: intermediate
readTimeMin: 23
tags: [sse, websocket, stomp, realtime, sseemitter, push-notification]
updatedAt: 2026-11-22
relatedQuestions: [q-spring-39, q-spring-40]
relatedArticles: [spring-mvc-rest-basics, spring-concurrency-models, redis-pubsub-streams, spring-rest-client]
---

Khách vừa thanh toán xong và đang nhìn màn hình "Đang xử lý". Nếu trạng thái đơn chỉ cập nhật khi khách bấm tải lại trang, họ sẽ bấm thanh toán lần nữa. Đẩy dữ liệu từ server xuống trình duyệt ngay khi có thay đổi nghe đơn giản, nhưng chọn sai kỹ thuật hoặc quên chuyện nhiều instance sau load balancer là service tốn tài nguyên vô ích hoặc thông báo gửi nhầm chỗ. Bài này so sánh ba cách phổ biến và cài đặt chúng trong Spring.

## 1. Tổng quan: đẩy dữ liệu realtime là gì và tại sao cần

Mục này trả lời: vì sao mô hình request/response thông thường không đủ, có những kỹ thuật nào để server chủ động gửi dữ liệu, và khi nào không cần chúng.

### 1.1 Vấn đề cần giải quyết

**ShopNow** có ba tính năng cần cập nhật tức thời:

- Trang theo dõi đơn hiển thị trạng thái "Đã thanh toán → Đang đóng gói → Đang giao" ngay khi kho cập nhật.
- Nhân viên chăm sóc khách hàng nhận thông báo khi có đơn khiếu nại mới.
- Trang chat hỗ trợ giữa khách và nhân viên.

Cách làm đầu tiên của đội là **polling**: trình duyệt gọi `GET /orders/{id}/status` mỗi 2 giây. Với 20.000 khách mở trang cùng lúc, server nhận 10.000 request mỗi giây (số liệu minh hoạ), trong đó hơn 99% trả về "không có gì mới". Database chịu tải từ những câu truy vấn vô ích, còn khách vẫn thấy trễ tới 2 giây. Giảm tần suất thì trễ hơn; tăng tần suất thì tốn hơn.

### 1.2 Đẩy dữ liệu realtime là gì

HTTP thông thường là **client hỏi, server trả lời**: server không thể tự gửi dữ liệu khi client không hỏi. **Đẩy dữ liệu realtime** (server push) là các kỹ thuật giữ một kênh mở giữa trình duyệt và server, để server gửi dữ liệu xuống ngay khi có sự kiện.

Có ba kỹ thuật chính:

- **Polling** (và biến thể **long polling**): client hỏi định kỳ; long polling giữ request mở tới khi có dữ liệu hoặc hết giờ, rồi client hỏi lại.
- **Server-Sent Events (SSE)**: một response HTTP không bao giờ kết thúc, server ghi từng sự kiện dạng văn bản vào đó. Chỉ đi **một chiều**, server xuống client. Trình duyệt có sẵn API `EventSource`, tự kết nối lại khi mất kết nối.
- **WebSocket**: bắt đầu bằng một request HTTP rồi "nâng cấp" thành kênh **hai chiều** độc lập với HTTP, cả hai bên gửi lúc nào cũng được.

Hình dung việc chờ đồ ăn ở quầy. Polling là cứ hai phút lại đi hỏi "xong chưa?". SSE là nhận một chiếc máy rung: quầy báo khi món xong, bạn không cần nói gì lại. WebSocket là gọi điện thoại: hai bên nói qua lại liên tục. Máy rung (SSE) đủ cho đa số trường hợp chỉ cần nghe tin; chỉ khi thật sự cần nói chuyện qua lại mới cần điện thoại.

```text
 Polling:    C ──GET──> S   C ──GET──> S   C ──GET──> S    (mỗi 2 s)
             C <──204── S   C <──204── S   C <──200── S

 SSE:        C ──GET /events──> S
             C <── event ────── S   ... <── event ── S      (1 kết nối, 1 chiều)

 WebSocket:  C ──GET Upgrade──> S ──101──>
             C <══════ khung dữ liệu hai chiều ══════> S
```

### 1.3 Dùng để làm gì

- **Theo dõi trạng thái**: đơn hàng, tiến độ xuất file báo cáo, tiến trình thanh toán (SSE).
- **Thông báo**: thông báo trong ứng dụng, cảnh báo cho nhân viên vận hành (SSE).
- **Bảng số liệu sống**: số đơn mỗi phút trên dashboard, giá cổ phiếu (SSE hoặc WebSocket).
- **Tương tác hai chiều tần suất cao**: chat, soạn thảo cộng tác, game nhiều người chơi (WebSocket).
- **Streaming kết quả dài**: câu trả lời của LLM hiện ra từng phần (SSE, đây là cách nhiều API AI dùng).

### 1.4 Vì sao chọn kỹ thuật nào (và khi nào không cần)

| Kỹ thuật | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Polling ngắn | Đơn giản nhất, chạy qua mọi proxy, không giữ kết nối | Trễ bằng chu kỳ hỏi, tốn tài nguyên khi nhiều client | Cập nhật hiếm, ít người dùng, chấp nhận trễ |
| Long polling | Trễ thấp, vẫn là HTTP thường | Mỗi sự kiện phải mở request mới, khó làm đúng | Môi trường chặn SSE/WebSocket |
| **SSE** | HTTP thường, tự kết nối lại, dễ cài đặt, qua proxy dễ | Một chiều, chỉ văn bản, giới hạn kết nối trên HTTP/1.1 | Server đẩy thông báo, trạng thái |
| **WebSocket** | Hai chiều, độ trễ thấp, nhị phân được | Giao thức riêng, cần xử lý kết nối lại, xác thực, mở rộng phức tạp hơn | Chat, cộng tác, game |

**Khi nào không cần realtime:**

- Dữ liệu thay đổi vài lần mỗi ngày (giá sản phẩm, danh mục): tải khi mở trang là đủ, hoặc polling thưa.
- Người nhận không mở ứng dụng (cần báo cho khách khi đơn được giao): dùng push notification của hệ điều hành, email hoặc SMS; SSE và WebSocket chỉ sống khi trang đang mở.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Xây REST API với Spring MVC](spring-mvc-rest-basics). Đọc thêm [mô hình đồng thời trong Spring](spring-concurrency-models) để hiểu xử lý bất đồng bộ.

- **Mục 2**: thuật ngữ: event stream, `SseEmitter`, handshake, STOMP, broker, heartbeat.
- **Mục 3**: SSE và WebSocket hoạt động ở mức giao thức; Spring giữ kết nối mà không giữ thread ra sao; vì sao nhiều instance gây khó.
- **Mục 4**: trạng thái đơn bằng SSE, thông báo cho nhân viên bằng STOMP, mở rộng ra nhiều instance bằng Redis.
- **Mục 5–6**: các bẫy (proxy, rò rỉ kết nối, giới hạn 6 kết nối) và cách chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn được kỹ thuật phù hợp cho một yêu cầu realtime và cài đặt nó chạy đúng trên nhiều instance.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Event stream** | Định dạng `text/event-stream` của SSE: mỗi sự kiện gồm các dòng `id:`, `event:`, `data:` | `data: {"status":"SHIPPED"}` |
| **`EventSource`** | API của trình duyệt để mở SSE, tự kết nối lại | `new EventSource('/orders/1/events')` |
| **`Last-Event-ID`** | Header trình duyệt gửi khi kết nối lại, chứa id sự kiện cuối đã nhận | Gửi bù sự kiện bị lỡ |
| **`SseEmitter`** | Lớp của Spring MVC đại diện cho một kết nối SSE | `emitter.send(...)` |
| **Handshake** | Request HTTP với header `Upgrade: websocket`; server trả `101 Switching Protocols` | Mở kết nối WebSocket |
| **STOMP** | Giao thức nhắn tin đơn giản chạy trên WebSocket: có đích (destination), subscribe, send | `/topic/complaints` |
| **Message broker** | Thành phần định tuyến message tới các subscriber | Simple broker trong bộ nhớ, RabbitMQ |
| **Heartbeat** | Gói nhỏ gửi định kỳ để giữ kết nối và phát hiện kết nối chết | Comment SSE `: ping` mỗi 20 s |
| **Fan-out** | Phát một sự kiện tới nhiều nơi nhận (mọi instance, mọi người theo dõi) | Redis Pub/Sub tới 6 instance |

**Mô hình tư duy:** realtime gồm hai nửa tách biệt. **Nửa kết nối**: trình duyệt nối tới instance nào, giữ kết nối thế nào, mất kết nối thì sao. **Nửa phân phối**: khi sự kiện xảy ra ở một nơi bất kỳ trong hệ thống, làm sao nó tới được đúng instance đang giữ kết nối của đúng người. Hầu hết sự cố đến từ việc chỉ nghĩ tới nửa đầu.

## 3. Cơ chế hoạt động

Mục này giải thích cách SSE và WebSocket hoạt động ở mức giao thức, cách Spring giữ hàng nghìn kết nối, và vấn đề khi có nhiều instance.

### 3.1 SSE: một response HTTP không kết thúc

1. Trình duyệt gửi `GET /orders/1001/events` với header `Accept: text/event-stream`.
2. Server trả `200`, `Content-Type: text/event-stream`, và **không đóng** response.
3. Mỗi khi có sự kiện, server ghi một khối văn bản, kết thúc bằng một dòng trống:

```text
id: 42
event: order-status
data: {"orderId":"ORD-1001","status":"PACKING"}

: ping            <- dòng bắt đầu bằng ":" là comment, dùng làm heartbeat

```

4. Mất kết nối (mạng chập chờn, server khởi động lại), `EventSource` tự kết nối lại sau vài giây và gửi header `Last-Event-ID: 42`. Server có thể dùng giá trị này để gửi bù các sự kiện sau id 42.

Hệ quả: SSE đi qua mọi hạ tầng HTTP (load balancer, xác thực bằng cookie, nén) gần như không cần cấu hình đặc biệt, ngoại trừ việc proxy **không được gom (buffer)** response, xem mục 5.1.

### 3.2 Spring giữ kết nối mà không giữ thread

Nếu mỗi kết nối SSE chiếm một thread Tomcat suốt thời gian mở, 200 thread chỉ phục vụ được 200 khách. Spring MVC tránh điều này bằng **xử lý bất đồng bộ của Servlet** (Servlet async):

```flow
title: SseEmitter giải phóng thread Tomcat
actors: Browser, TomcatThread, Controller, OrderEvents
Browser -> TomcatThread: GET /orders/1001/events
TomcatThread -> Controller: subscribe(orderId)
Controller --> TomcatThread: return SseEmitter | Lưu emitter vào registry
TomcatThread -> TomcatThread: startAsync(), thread trở về pool | Kết nối vẫn mở, không giữ thread
note: ... vài phút sau ...
OrderEvents -> Controller: OrderStatusChanged(1001, SHIPPED) | Từ Kafka, Redis hoặc service nội bộ
Controller -> Browser: emitter.send(event) | Ghi trên thread của nơi phát sự kiện
```

Controller trả về `SseEmitter` ngay; Spring chuyển request sang chế độ async và trả thread về pool. Kết nối TCP vẫn mở, chỉ tốn một ít bộ nhớ và một file descriptor. Khi có sự kiện, bất kỳ thread nào cũng có thể gọi `emitter.send(...)`. Vì vậy một instance Spring MVC giữ được hàng nghìn kết nối SSE; giới hạn thực tế là bộ nhớ, số file descriptor và cấu hình của load balancer.

`SseEmitter` có **timeout**: hết giờ thì Spring đóng kết nối và trình duyệt tự kết nối lại. Nếu không truyền timeout vào constructor, Spring dùng `spring.mvc.async.request-timeout`, và nếu thuộc tính đó cũng không đặt thì dùng mặc định của server (Tomcat là 30 giây).

### 3.3 WebSocket và STOMP

**WebSocket** bắt đầu bằng một request HTTP có header `Upgrade: websocket`. Server đồng ý bằng mã `101`, từ đó kết nối TCP không còn là HTTP nữa mà là các **khung** (frame) dữ liệu hai chiều.

WebSocket chỉ định nghĩa cách gửi khung, không nói khung đó có nghĩa gì. Tự định nghĩa "khung này là đăng ký nhận thông báo, khung kia là tin nhắn chat" rất tốn công, nên Spring hỗ trợ **STOMP**, một giao thức nhắn tin đơn giản chạy trên WebSocket:

```text
 Client                         Spring (STOMP)                 Broker
 CONNECT ─────────────────────> xác thực
 SUBSCRIBE /topic/complaints ─> đăng ký ───────────────────> lưu subscriber
 SEND /app/chat.send ─────────> @MessageMapping("/chat.send")
                                  xử lý, gọi convertAndSend ─> /topic/chat.42
 MESSAGE /topic/chat.42 <──────────────────────────────────── phát tới subscriber
```

- Đích bắt đầu bằng `/app` đi vào method `@MessageMapping` của bạn (giống controller).
- Đích bắt đầu bằng `/topic`, `/queue` đi tới **broker**. Broker mặc định là **simple broker** trong bộ nhớ của từng instance; với nhiều instance, bạn dùng **broker relay** tới RabbitMQ hoặc ActiveMQ.
- `/user/...` là đích riêng cho từng người dùng: Spring dịch nó thành phiên kết nối của người đó.

### 3.4 Vì sao nhiều instance làm hỏng thông báo

Order service chạy 6 instance sau load balancer. Khách A mở trang theo dõi, kết nối SSE rơi vào **instance 2**. Kho cập nhật trạng thái đơn qua API, request rơi vào **instance 5**. Instance 5 tìm trong registry của nó và không thấy kết nối nào của khách A, vì kết nối nằm ở instance 2. Thông báo bị mất, và lỗi này không xuất hiện khi test local với một instance.

```text
                     ┌── instance 2: giữ SSE của khách A
 Browser A ──SSE─────┘
 Kho ──PUT status──> instance 5: sự kiện xảy ra ở đây, không có kết nối của A
                     -> cần kênh fan-out: instance 5 phát, mọi instance nhận,
                        instance nào giữ kết nối của A thì gửi
```

Lời giải là tách **nửa phân phối** ra một kênh chung: Redis Pub/Sub, Kafka (mỗi instance một consumer group riêng để nhận mọi message), hoặc broker relay của STOMP. Sticky session ở load balancer **không** giải quyết vấn đề này, vì sự kiện có thể phát sinh ở bất kỳ instance nào.

## 4. Sử dụng trong thực tế

Mục này cài đặt ba tính năng của ShopNow: trạng thái đơn bằng SSE, thông báo cho nhân viên bằng STOMP, và fan-out qua Redis để chạy trên nhiều instance.

### 4.1 Registry giữ các kết nối SSE

Đầu tiên cần một chỗ lưu các `SseEmitter` đang mở, theo mã đơn. Đoạn code dưới đây là registry tối giản. Để ý ba callback dọn dẹp: thiếu chúng là rò rỉ bộ nhớ.

```java
@Component
public class OrderStreamRegistry {
    private final Map<String, Set<SseEmitter>> byOrder = new ConcurrentHashMap<>();

    public SseEmitter register(String orderId) {
        SseEmitter emitter = new SseEmitter(Duration.ofMinutes(10).toMillis());
        byOrder.computeIfAbsent(orderId, k -> ConcurrentHashMap.newKeySet()).add(emitter);
        Runnable remove = () -> byOrder.computeIfPresent(orderId, (k, set) -> {
            set.remove(emitter);
            return set.isEmpty() ? null : set;
        });
        emitter.onCompletion(remove);   // client đóng tab hoặc complete()
        emitter.onTimeout(remove);      // hết 10 phút, trình duyệt tự nối lại
        emitter.onError(e -> remove.run());
        return emitter;
    }

    public void publishLocal(String orderId, OrderStatusEvent event) {
        for (SseEmitter emitter : byOrder.getOrDefault(orderId, Set.of())) {
            try {
                emitter.send(SseEmitter.event().id(event.eventId()).name("order-status").data(event));
            } catch (IOException | IllegalStateException e) {
                emitter.completeWithError(e);   // client đã đi, kích hoạt dọn dẹp
            }
        }
    }
}
```

Một đơn có thể có nhiều kết nối (khách mở hai tab, mở trên cả điện thoại), nên mỗi đơn giữ một `Set`. `send` ném `IOException` khi client đã ngắt; bắt lỗi và đóng emitter để registry tự dọn.

### 4.2 Endpoint SSE và kiểm tra quyền

Controller dưới đây mở luồng sự kiện cho một đơn. Để ý việc kiểm tra quyền trước khi mở luồng và việc gửi ngay trạng thái hiện tại.

```java
@RestController
@RequiredArgsConstructor
public class OrderStreamController {
    private final OrderStreamRegistry registry;
    private final OrderQueryService orders;

    @GetMapping(path = "/orders/{orderId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable String orderId, Principal principal,
                             HttpServletResponse response) throws IOException {
        OrderView order = orders.findOwnedBy(orderId, principal.getName()); // 404 nếu không phải đơn của mình
        response.setHeader("X-Accel-Buffering", "no");                     // báo nginx không gom response
        SseEmitter emitter = registry.register(orderId);
        emitter.send(SseEmitter.event().name("order-status").data(order.status())); // trạng thái hiện tại
        return emitter;
    }
}
```

Gửi trạng thái hiện tại ngay khi kết nối giải quyết hai vấn đề: khách thấy dữ liệu tức thì, và nếu có sự kiện xảy ra đúng lúc trình duyệt đang kết nối lại, khách không bị lỡ trạng thái mới nhất. `EventSource` gửi kèm cookie của trang, nên xác thực bằng session hoặc cookie hoạt động bình thường. Lưu ý `EventSource` không cho đặt header tuỳ ý như `Authorization`; nếu dùng token, hãy dùng cookie hoặc thư viện SSE dựa trên `fetch`, tránh đặt token vào query string vì nó lọt vào log truy cập.

Phía trình duyệt chỉ cần vài dòng: `const es = new EventSource('/orders/ORD-1001/events'); es.addEventListener('order-status', e => render(JSON.parse(e.data)));`.

### 4.3 Heartbeat để kết nối không bị cắt

Load balancer và proxy thường cắt kết nối im lặng quá lâu (AWS ALB mặc định 60 giây, nginx `proxy_read_timeout` mặc định 60 giây). Đơn hàng có thể không đổi trạng thái trong 30 phút, nên cần gửi heartbeat định kỳ. Đoạn code dưới đây thêm method gửi comment tới mọi kết nối mỗi 20 giây.

```java
// Trong OrderStreamRegistry; cần @EnableScheduling ở một lớp cấu hình
@Scheduled(fixedRate = 20_000)
public void heartbeat() {
    byOrder.values().forEach(set -> set.forEach(emitter -> {
        try {
            emitter.send(SseEmitter.event().comment("ping"));
        } catch (IOException | IllegalStateException e) {
            emitter.completeWithError(e);
        }
    }));
}
```

Comment SSE (dòng bắt đầu bằng `:`) bị trình duyệt bỏ qua nên không làm phiền code phía client. Heartbeat còn giúp server phát hiện kết nối chết sớm: lần gửi thất bại kích hoạt dọn dẹp thay vì giữ emitter "ma" tới khi hết timeout.

### 4.4 Fan-out qua Redis Pub/Sub cho nhiều instance

Để giải quyết vấn đề ở mục 3.4, mọi instance phát sự kiện vào một kênh Redis, và mọi instance đều nghe kênh đó rồi gửi cho các kết nối mình đang giữ. Đoạn code dưới đây dùng Spring Data Redis.

```java
@Configuration
class OrderEventsFanout {
    static final ChannelTopic TOPIC = new ChannelTopic("order-status");

    @Bean
    RedisMessageListenerContainer orderStatusListener(RedisConnectionFactory cf,
                                                      OrderStreamRegistry registry,
                                                      ObjectMapper mapper) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(cf);
        container.addMessageListener((message, pattern) -> {
            try {
                var event = mapper.readValue(message.getBody(), OrderStatusEvent.class);
                registry.publishLocal(event.orderId(), event);   // chỉ gửi kết nối của instance này
            } catch (IOException e) {
                LoggerFactory.getLogger(OrderEventsFanout.class).warn("Sự kiện lỗi định dạng", e);
            }
        }, TOPIC);
        return container;
    }
}

@Service
@RequiredArgsConstructor
class OrderStatusPublisher {
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    void publish(OrderStatusEvent event) throws JsonProcessingException {
        redis.convertAndSend(OrderEventsFanout.TOPIC.getTopic(), mapper.writeValueAsString(event));
    }
}
```

Khi kho cập nhật trạng thái ở instance 5, `OrderStatusPublisher` đẩy sự kiện vào Redis; cả 6 instance nhận được, nhưng chỉ instance 2 (đang giữ kết nối của khách A) có emitter để gửi. Redis Pub/Sub **không lưu** message: instance đang khởi động lại sẽ lỡ sự kiện. Điều đó chấp nhận được ở đây vì khi trình duyệt kết nối lại, endpoint gửi ngay trạng thái hiện tại (mục 4.2). Nếu cần đảm bảo không mất sự kiện, dùng Redis Streams hoặc Kafka. Gọi `publish` sau khi transaction cập nhật trạng thái đã commit (ví dụ trong `@TransactionalEventListener`), để không thông báo một trạng thái rồi bị rollback.

### 4.5 Thông báo cho nhân viên bằng STOMP

Nhân viên chăm sóc khách hàng cần nhận khiếu nại mới và trả lời chat, nên dùng WebSocket với STOMP. Cấu hình dưới đây khai báo endpoint kết nối và broker. Để ý `setAllowedOrigins` và tiền tố đích.

```java
@Configuration
@EnableWebSocketMessageBroker
class StompConfig implements WebSocketMessageBrokerConfigurer {

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOrigins("https://admin.shopnow.vn");   // chặn trang lạ mở kết nối
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
        // Một instance: simple broker trong bộ nhớ
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[] {10_000, 10_000})
                .setTaskScheduler(stompHeartbeatScheduler());
        // Nhiều instance: thay bằng relay tới RabbitMQ (bật plugin STOMP)
        // registry.enableStompBrokerRelay("/topic", "/queue").setRelayHost("rabbitmq");
    }

    @Bean
    ThreadPoolTaskScheduler stompHeartbeatScheduler() {
        return new ThreadPoolTaskScheduler();
    }
}
```

Gửi thông báo tới một nhân viên cụ thể bằng `SimpMessagingTemplate`. Đoạn code dưới đây gửi tới hàng đợi riêng của nhân viên được phân công và phát cho cả nhóm.

```java
@Service
@RequiredArgsConstructor
class ComplaintNotifier {
    private final SimpMessagingTemplate messaging;

    void notifyNewComplaint(Complaint c) {
        // Riêng nhân viên được giao: client subscribe "/user/queue/complaints"
        messaging.convertAndSendToUser(c.assigneeUsername(), "/queue/complaints", c.summary());
        // Cả nhóm cùng xem bảng khiếu nại: client subscribe "/topic/complaints"
        messaging.convertAndSend("/topic/complaints", c.summary());
    }
}
```

`convertAndSendToUser` dựa vào `Principal` gắn với phiên WebSocket lúc handshake (từ Spring Security). Với simple broker, thông báo chỉ tới được người đang kết nối vào **cùng instance**; trên nhiều instance, bật broker relay như dòng comment ở trên để RabbitMQ phân phối, hoặc kết hợp fan-out như mục 4.4.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây thường chỉ lộ ra trên môi trường thật, nơi có proxy, nhiều instance và hàng nghìn kết nối.

### 5.1 Proxy gom response, sự kiện tới trễ hoặc dồn cục

- **Triệu chứng:** local chạy tốt; lên môi trường thật, sự kiện tới trễ vài chục giây hoặc tới cùng lúc nhiều sự kiện.
- **Nguyên nhân:** nginx (và một số proxy, CDN) mặc định **buffer** response trước khi gửi cho client; nén gzip cũng có thể giữ dữ liệu chờ đủ khối.
- **Cách phát hiện:** `curl -N` gọi thẳng vào instance thấy sự kiện tới ngay, gọi qua proxy thì không.
- **Cách sửa:** đặt header `X-Accel-Buffering: no` (nginx hiểu) hoặc `proxy_buffering off` cho đường dẫn SSE; tắt nén cho `text/event-stream`. Với WebSocket qua nginx, cần `proxy_http_version 1.1` cùng header `Upgrade` và `Connection "upgrade"`.

### 5.2 Rò rỉ emitter và bộ nhớ tăng dần

- **Triệu chứng:** heap tăng đều theo ngày, số emitter trong registry lớn hơn nhiều so với số người đang online.
- **Nguyên nhân:** không đăng ký `onCompletion`/`onTimeout`/`onError`, hoặc không xử lý lỗi khi `send`; emitter của client đã đi vẫn nằm trong map.
- **Cách phát hiện:** thêm metric (gauge) đếm số emitter; heap dump thấy hàng nghìn `SseEmitter`.
- **Cách sửa:** luôn đăng ký đủ ba callback, đóng emitter khi `send` lỗi, gửi heartbeat để phát hiện kết nối chết sớm, đặt timeout hữu hạn.

### 5.3 Giới hạn 6 kết nối trên HTTP/1.1

- **Triệu chứng:** khách mở 6 tab ShopNow thì tab thứ 7 treo, mọi request khác (kể cả API thường) cũng chờ.
- **Nguyên nhân:** trên HTTP/1.1, trình duyệt giới hạn khoảng 6 kết nối đồng thời tới một domain; mỗi tab giữ một kết nối SSE chiếm dần hết suất.
- **Cách phát hiện:** tab Network của DevTools thấy request ở trạng thái "Stalled"/"Pending".
- **Cách sửa:** phục vụ qua HTTP/2 (nhiều luồng trên một kết nối); gộp mọi loại sự kiện của người dùng vào **một** kết nối SSE thay vì mỗi tính năng một kết nối; cân nhắc chia sẻ kết nối giữa các tab.

### 5.4 Thông báo không tới khi chạy nhiều instance

- **Triệu chứng:** khách thỉnh thoảng không nhận cập nhật, tỉ lệ thất bại khoảng (n−1)/n với n instance.
- **Nguyên nhân:** sự kiện phát sinh ở instance không giữ kết nối, như mục 3.4; hoặc dùng simple broker của STOMP trên nhiều instance.
- **Cách phát hiện:** chỉ xảy ra khi số instance lớn hơn 1; log thấy instance phát sự kiện không có emitter nào cho đơn đó.
- **Cách sửa:** fan-out qua Redis Pub/Sub, Kafka hoặc broker relay; test với ít nhất hai instance.

### 5.5 Deploy làm hàng nghìn client kết nối lại cùng lúc

- **Triệu chứng:** mỗi lần deploy, CPU và số kết nối tới database tăng vọt trong vài giây đầu.
- **Nguyên nhân:** instance dừng làm rơi mọi kết nối; tất cả trình duyệt kết nối lại gần như đồng thời, và endpoint truy vấn trạng thái hiện tại cho từng kết nối.
- **Cách phát hiện:** biểu đồ request vào endpoint SSE có đỉnh nhọn trùng thời điểm deploy.
- **Cách sửa:** gửi trường `retry:` với giá trị ngẫu nhiên trong một khoảng để trải đều thời gian kết nối lại; cache trạng thái hiện tại; rolling deploy từng instance một.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp bạn chọn kỹ thuật và cách phân phối sự kiện.

| Tiêu chí | Polling | SSE | WebSocket + STOMP |
|---|---|---|---|
| Chiều dữ liệu | Client hỏi | Server xuống client | Hai chiều |
| Độ trễ | Bằng chu kỳ hỏi | Thấp | Thấp |
| Hạ tầng | Không cần gì | HTTP thường, tắt buffer ở proxy | Proxy hỗ trợ Upgrade, xác thực ở handshake |
| Kết nối lại | Không cần | Trình duyệt tự làm, có `Last-Event-ID` | Phải tự làm ở client |
| Độ phức tạp phía server | Thấp | Thấp đến trung bình | Trung bình đến cao |
| Ví dụ | Kiểm tra cập nhật mỗi phút | Trạng thái đơn, thông báo, stream LLM | Chat, cộng tác, game |

**Kênh phân phối giữa các instance:**

| Kênh | Lưu message? | Hợp khi |
|---|---|---|
| Redis Pub/Sub | Không | Đã có Redis, chấp nhận lỡ sự kiện khi instance khởi động lại |
| Redis Streams, Kafka | Có | Cần gửi bù, khối lượng lớn |
| Broker relay STOMP (RabbitMQ) | Tuỳ cấu hình | Đã dùng STOMP, cần `/user` destination trên nhiều instance |

**Cây quyết định nhanh:**

```text
Client có cần gửi dữ liệu liên tục lên server qua cùng kênh?
  ├─ Có  -> WebSocket (+ STOMP nếu có nhiều loại message, nhiều người nhận)
  └─ Không -> cập nhật có thường xuyên và cần trễ thấp?
              ├─ Có  -> SSE
              └─ Không -> polling thưa hoặc tải khi mở trang
Chạy > 1 instance? -> luôn cần kênh fan-out
Người nhận không mở ứng dụng? -> push notification, email, SMS
```

## 7. Góc phỏng vấn

Câu hỏi realtime kiểm tra bạn có phân biệt được các kỹ thuật và có nghĩ tới bài toán nhiều instance hay không.

:::interview "Đẩy trạng thái đơn hàng realtime tới trình duyệt: polling, SSE hay WebSocket?"
**Câu trả lời tốt:** Trạng thái đơn chỉ đi một chiều từ server xuống, nên tôi chọn SSE: chạy trên HTTP thường, trình duyệt tự kết nối lại và gửi `Last-Event-ID`. Trong Spring MVC dùng `SseEmitter`, request chuyển sang async nên không giữ thread Tomcat. Cần heartbeat để không bị load balancer cắt, tắt buffer ở proxy, dọn emitter khi hoàn tất, timeout hoặc lỗi, và gửi trạng thái hiện tại ngay khi kết nối. WebSocket chỉ cần khi có giao tiếp hai chiều như chat. Polling chấp nhận được nếu cập nhật thưa và ít người dùng.

**Câu trả lời bị trừ điểm:** "Dùng WebSocket cho mọi thứ realtime", hoặc không biết SSE.
:::

:::interview "Chạy 6 instance sau load balancer, làm sao thông báo tới đúng người dùng?"
**Câu trả lời tốt:** Kết nối của người dùng chỉ nằm ở một instance, còn sự kiện có thể phát sinh ở instance khác, nên cần tách phần phân phối: instance phát sự kiện đẩy vào kênh chung (Redis Pub/Sub, Kafka với consumer group riêng cho mỗi instance, hoặc broker relay RabbitMQ cho STOMP); mọi instance nhận và chỉ instance giữ kết nối mới gửi. Sticky session không giải quyết được vì vấn đề nằm ở nơi phát sinh sự kiện. Nếu kênh không lưu message, client phải lấy lại trạng thái hiện tại khi kết nối lại.

**Câu trả lời bị trừ điểm:** "Bật sticky session là xong".
:::

## Key takeaways

- Server chỉ cần đẩy xuống thì dùng SSE; cần giao tiếp hai chiều liên tục mới dùng WebSocket; polling cho cập nhật thưa.
- `SseEmitter` dùng Servlet async nên kết nối mở không giữ thread Tomcat; giới hạn là bộ nhớ và file descriptor.
- Luôn dọn emitter khi complete, timeout, lỗi; gửi heartbeat để không bị proxy cắt và phát hiện kết nối chết.
- Proxy phải tắt buffer cho SSE và hỗ trợ Upgrade cho WebSocket; HTTP/1.1 giới hạn khoảng 6 kết nối mỗi domain.
- Nhiều instance cần kênh fan-out (Redis, Kafka, broker relay); sticky session không giải quyết được.
- Khi kết nối (lại), gửi ngay trạng thái hiện tại để client không lỡ cập nhật trong lúc mất kết nối.
