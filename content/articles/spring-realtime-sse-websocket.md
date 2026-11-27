---
id: art-spring-realtime-sse-websocket
slug: spring-realtime-sse-websocket
title: "Đẩy dữ liệu realtime trong Spring: polling, Server-Sent Events và WebSocket"
summary: "Chọn giữa polling, SSE và WebSocket để đẩy cập nhật tới trình duyệt; cài đặt bằng SseEmitter và STOMP trong Spring, gửi tới đúng người dùng và chạy được trên nhiều instance sau load balancer."
topic: spring
subtopic: "Spring MVC"
level: intermediate
readTimeMin: 25
tags: [sse, websocket, stomp, realtime, sseemitter, push-notification]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-39, q-spring-40]
relatedArticles: [spring-mvc-rest-basics, spring-concurrency-models, redis-pubsub-streams, spring-rest-client]
---

Khách vừa thanh toán xong và đang nhìn màn hình "Đang xử lý". Nếu trạng thái đơn chỉ cập nhật khi khách bấm tải lại trang, rất có thể họ sẽ bấm thanh toán thêm lần nữa.

Đẩy dữ liệu từ server xuống trình duyệt ngay khi có thay đổi nghe thì đơn giản. Nhưng chọn sai kỹ thuật, hoặc quên rằng có nhiều instance chạy sau load balancer, thì hoặc service tốn tài nguyên vô ích, hoặc thông báo bị gửi nhầm chỗ. Bài này so sánh ba cách phổ biến, rồi cài đặt chúng trong Spring.

## 1. Tổng quan: đẩy dữ liệu realtime là gì và tại sao cần

Mục này trả lời ba câu hỏi: vì sao mô hình request/response thông thường không đủ, có những kỹ thuật nào để server chủ động gửi dữ liệu, và khi nào không cần tới chúng.

### 1.1 Vấn đề cần giải quyết

**ShopNow** có ba tính năng cần cập nhật tức thời:

- Trang theo dõi đơn hiển thị trạng thái "Đã thanh toán → Đang đóng gói → Đang giao" ngay khi kho cập nhật.
- Nhân viên chăm sóc khách hàng nhận thông báo khi có đơn khiếu nại mới.
- Trang chat hỗ trợ giữa khách và nhân viên.

Cách làm đầu tiên của đội là **polling**: trình duyệt gọi `GET /orders/{id}/status` mỗi 2 giây.

Với 20.000 khách mở trang cùng lúc, server nhận 10.000 request mỗi giây (số liệu minh hoạ). Hơn 99% trong số đó trả về "không có gì mới". Kết quả là hai vấn đề cùng lúc:

- database chịu tải từ những câu truy vấn vô ích;
- khách vẫn thấy trạng thái trễ tới 2 giây.

Polling rơi vào thế kẹt: giảm tần suất hỏi thì trễ hơn, tăng tần suất thì tốn hơn.

### 1.2 Đẩy dữ liệu realtime là gì

HTTP thông thường hoạt động theo kiểu **client hỏi, server trả lời**. Server không thể tự gửi dữ liệu khi client không hỏi.

**Đẩy dữ liệu realtime** (server push) là các kỹ thuật giữ một kênh mở giữa trình duyệt và server, để server gửi dữ liệu xuống ngay khi có sự kiện. Có ba kỹ thuật chính.

**Polling**, và biến thể **long polling**. Với polling, client hỏi định kỳ. Với long polling, server giữ request mở tới khi có dữ liệu hoặc hết giờ; sau đó client hỏi lại.

**Server-Sent Events (SSE).** Đây là một response HTTP không bao giờ kết thúc; server ghi từng sự kiện dạng văn bản vào đó. Dữ liệu chỉ đi **một chiều**, từ server xuống client. Trình duyệt có sẵn API `EventSource`, tự kết nối lại khi mất kết nối.

**WebSocket.** Bắt đầu bằng một request HTTP, rồi "nâng cấp" thành một kênh **hai chiều** độc lập với HTTP. Cả hai bên đều gửi được dữ liệu bất cứ lúc nào.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới việc chờ đồ ăn ở quầy.

- **Polling** là cứ hai phút lại ra hỏi "xong chưa?".
- **SSE** là nhận một chiếc máy rung: quầy báo khi món xong, bạn không cần nói gì lại.
- **WebSocket** là gọi điện thoại: hai bên nói qua nói lại liên tục.

Máy rung (SSE) đủ cho đa số trường hợp chỉ cần nghe tin. Chỉ khi thật sự cần trao đổi qua lại mới cần tới điện thoại (WebSocket).

```text
 Polling:    C ──GET──> S   C ──GET──> S   C ──GET──> S    (mỗi 2 s)
             C <──204── S   C <──204── S   C <──200── S

 SSE:        C ──GET /events──> S
             C <── event ────── S   ... <── event ── S      (1 kết nối, 1 chiều)

 WebSocket:  C ──GET Upgrade──> S ──101──>
             C <══════ khung dữ liệu hai chiều ══════> S
```

### 1.3 Dùng để làm gì

- **Theo dõi trạng thái** đơn hàng, tiến độ xuất báo cáo, tiến trình thanh toán: SSE.
- **Thông báo** trong ứng dụng, cảnh báo cho nhân viên vận hành: SSE.
- **Bảng số liệu sống**, như số đơn mỗi phút trên dashboard, giá cổ phiếu: SSE hoặc WebSocket.
- **Tương tác hai chiều tần suất cao**, như chat, soạn thảo cộng tác, game nhiều người chơi: WebSocket.
- **Streaming kết quả dài**, như câu trả lời của LLM hiện ra từng phần: SSE. Đây là cách nhiều API AI đang dùng.

### 1.4 Vì sao chọn kỹ thuật nào (và khi nào không cần)

| Kỹ thuật | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Polling ngắn | Đơn giản nhất, chạy qua mọi proxy, không giữ kết nối | Trễ bằng chu kỳ hỏi, tốn tài nguyên khi nhiều client | Cập nhật hiếm, ít người dùng, chấp nhận trễ |
| Long polling | Trễ thấp, vẫn là HTTP thường | Mỗi sự kiện phải mở request mới, khó làm đúng | Môi trường chặn SSE/WebSocket |
| **SSE** | HTTP thường, tự kết nối lại, dễ cài đặt, qua proxy dễ | Một chiều, chỉ văn bản, giới hạn kết nối trên HTTP/1.1 | Server đẩy thông báo, trạng thái |
| **WebSocket** | Hai chiều, độ trễ thấp, nhị phân được | Giao thức riêng, cần xử lý kết nối lại, xác thực, mở rộng phức tạp hơn | Chat, cộng tác, game |

**Khi nào không cần realtime:**

- **Dữ liệu chỉ thay đổi vài lần mỗi ngày**, như giá sản phẩm, danh mục. Tải khi mở trang là đủ, hoặc dùng polling thưa.
- **Người nhận không mở ứng dụng**, ví dụ cần báo cho khách khi đơn được giao. Hãy dùng push notification của hệ điều hành, email hoặc SMS. SSE và WebSocket chỉ hoạt động khi trang đang mở.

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

**Mô hình tư duy:** một tính năng realtime gồm hai nửa tách biệt.

1. **Nửa kết nối:** trình duyệt nối tới instance nào, kết nối được giữ thế nào, mất kết nối thì sao.
2. **Nửa phân phối:** khi sự kiện xảy ra ở một nơi bất kỳ trong hệ thống, làm sao nó tới được đúng instance đang giữ kết nối của đúng người.

Hầu hết sự cố đến từ việc chỉ nghĩ tới nửa đầu.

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

4. Khi mất kết nối (mạng chập chờn, server khởi động lại), `EventSource` tự kết nối lại sau vài giây, kèm header `Last-Event-ID: 42`. Server có thể dùng giá trị này để gửi bù các sự kiện có id sau 42.

**Hệ quả:** SSE đi qua mọi hạ tầng HTTP (load balancer, xác thực bằng cookie, nén) gần như không cần cấu hình đặc biệt. Chỉ có một ngoại lệ: proxy **không được gom (buffer)** response, xem mục 5.1.

### 3.2 Spring giữ kết nối mà không giữ thread

Nếu mỗi kết nối SSE chiếm một thread Tomcat suốt thời gian mở, thì 200 thread chỉ phục vụ được 200 khách. Spring MVC tránh điều này nhờ cơ chế **xử lý bất đồng bộ của Servlet** (Servlet async):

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

Diễn giải:

1. Controller trả về `SseEmitter` ngay lập tức.
2. Spring chuyển request sang chế độ async, và trả thread về pool.
3. Kết nối TCP vẫn mở, chỉ tốn một ít bộ nhớ và một file descriptor.
4. Khi có sự kiện, **bất kỳ** thread nào cũng có thể gọi `emitter.send(...)`.

Vì vậy một instance Spring MVC giữ được hàng nghìn kết nối SSE. Giới hạn thực tế nằm ở bộ nhớ, số file descriptor, và cấu hình của load balancer.

**Timeout của `SseEmitter`.** Hết giờ, Spring đóng kết nối, và trình duyệt tự kết nối lại. Giá trị timeout được xác định theo thứ tự:

- giá trị truyền vào constructor của `SseEmitter`;
- nếu không có, dùng `spring.mvc.async.request-timeout`;
- nếu cũng không đặt, dùng mặc định của server (Tomcat là 30 giây).

### 3.3 WebSocket và STOMP

**WebSocket** bắt đầu bằng một request HTTP có header `Upgrade: websocket`. Server đồng ý bằng mã `101`. Từ lúc đó, kết nối TCP không còn là HTTP nữa, mà là các **khung** (frame) dữ liệu đi hai chiều.

WebSocket chỉ định nghĩa cách gửi khung, không nói khung đó mang ý nghĩa gì. Tự định nghĩa kiểu "khung này là đăng ký nhận thông báo, khung kia là tin nhắn chat" rất tốn công. Vì vậy Spring hỗ trợ **STOMP**, một giao thức nhắn tin đơn giản chạy trên WebSocket:

```text
 Client                         Spring (STOMP)                 Broker
 CONNECT ─────────────────────> xác thực
 SUBSCRIBE /topic/complaints ─> đăng ký ───────────────────> lưu subscriber
 SEND /app/chat.send ─────────> @MessageMapping("/chat.send")
                                  xử lý, gọi convertAndSend ─> /topic/chat.42
 MESSAGE /topic/chat.42 <──────────────────────────────────── phát tới subscriber
```

Ba loại đích (destination) cần phân biệt:

- **Đích bắt đầu bằng `/app`** đi vào method `@MessageMapping` của bạn, tương tự controller.
- **Đích bắt đầu bằng `/topic`, `/queue`** đi tới **broker**. Broker mặc định là **simple broker**, nằm trong bộ nhớ của từng instance. Với nhiều instance, bạn dùng **broker relay** tới RabbitMQ hoặc ActiveMQ.
- **Đích `/user/...`** là đích riêng của từng người dùng. Spring dịch nó thành phiên kết nối của đúng người đó.

### 3.4 Vì sao nhiều instance làm hỏng thông báo

Order service chạy 6 instance sau load balancer. Chuyện sau xảy ra:

1. Khách A mở trang theo dõi; kết nối SSE của A rơi vào **instance 2**.
2. Kho cập nhật trạng thái đơn qua API; request này rơi vào **instance 5**.
3. Instance 5 tìm trong registry của nó, không thấy kết nối nào của khách A, vì kết nối nằm ở instance 2.
4. Thông báo bị mất.

Lỗi này không bao giờ xuất hiện khi test local với một instance.

```text
                     ┌── instance 2: giữ SSE của khách A
 Browser A ──SSE─────┘
 Kho ──PUT status──> instance 5: sự kiện xảy ra ở đây, không có kết nối của A
                     -> cần kênh fan-out: instance 5 phát, mọi instance nhận,
                        instance nào giữ kết nối của A thì gửi
```

Lời giải là tách **nửa phân phối** ra một kênh chung. Có ba lựa chọn:

- Redis Pub/Sub;
- Kafka, với mỗi instance một consumer group riêng để nhận mọi message;
- broker relay của STOMP.

Lưu ý: sticky session ở load balancer **không** giải quyết được vấn đề này. Sticky session chỉ đưa request của khách A về instance 2, còn sự kiện vẫn có thể phát sinh ở bất kỳ instance nào.

## 4. Sử dụng trong thực tế

Mục này cài đặt ba tính năng của ShopNow: trạng thái đơn bằng SSE, thông báo cho nhân viên bằng STOMP, và fan-out qua Redis để chạy trên nhiều instance.

### 4.1 Registry giữ các kết nối SSE

Đầu tiên cần một nơi lưu các `SseEmitter` đang mở, nhóm theo mã đơn. Đoạn code dưới đây là một registry tối giản. Để ý ba callback dọn dẹp: thiếu chúng là rò rỉ bộ nhớ.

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

Hai điểm cần hiểu:

- **Mỗi đơn giữ một `Set`**, vì một đơn có thể có nhiều kết nối: khách mở hai tab, hoặc mở trên cả điện thoại.
- **`send` ném `IOException` khi client đã ngắt.** Bắt lỗi đó và gọi `completeWithError`, để callback dọn dẹp chạy và registry tự xoá emitter.

### 4.2 Endpoint SSE và kiểm tra quyền

Controller dưới đây mở luồng sự kiện cho một đơn. Để ý hai việc: kiểm tra quyền trước khi mở luồng, và gửi ngay trạng thái hiện tại.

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

**Vì sao gửi ngay trạng thái hiện tại.** Việc này giải quyết hai vấn đề:

- khách thấy dữ liệu tức thì, không phải chờ sự kiện tiếp theo;
- nếu có sự kiện xảy ra đúng lúc trình duyệt đang kết nối lại, khách vẫn không bị lỡ trạng thái mới nhất.

**Về xác thực.** `EventSource` tự gửi kèm cookie của trang, nên xác thực bằng session hay cookie hoạt động bình thường.

Nhưng `EventSource` không cho đặt header tuỳ ý như `Authorization`. Nếu dùng token, hãy dùng cookie, hoặc một thư viện SSE dựa trên `fetch`. Tránh đặt token vào query string, vì nó sẽ lọt vào log truy cập.

**Phía trình duyệt** chỉ cần vài dòng: `const es = new EventSource('/orders/ORD-1001/events'); es.addEventListener('order-status', e => render(JSON.parse(e.data)));`.

### 4.3 Heartbeat để kết nối không bị cắt

Load balancer và proxy thường cắt những kết nối im lặng quá lâu. AWS ALB mặc định cắt sau 60 giây; `proxy_read_timeout` của nginx mặc định cũng 60 giây.

Trong khi đó, một đơn hàng có thể không đổi trạng thái suốt 30 phút. Vì vậy cần gửi heartbeat định kỳ. Đoạn code dưới đây thêm một method gửi comment tới mọi kết nối, mỗi 20 giây:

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

Heartbeat mang lại hai lợi ích:

- **Giữ kết nối sống.** Comment SSE (dòng bắt đầu bằng `:`) bị trình duyệt bỏ qua, nên không làm phiền code phía client.
- **Phát hiện kết nối chết sớm.** Lần gửi thất bại kích hoạt dọn dẹp ngay, thay vì giữ emitter "ma" cho tới khi hết timeout.

### 4.4 Fan-out qua Redis Pub/Sub cho nhiều instance

Để giải quyết vấn đề ở mục 3.4, ý tưởng là:

- instance nào phát sinh sự kiện thì đẩy nó vào một kênh Redis;
- mọi instance đều nghe kênh đó, rồi gửi sự kiện cho các kết nối mà mình đang giữ.

Đoạn code dưới đây dùng Spring Data Redis:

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

Áp vào tình huống ở mục 3.4: kho cập nhật trạng thái ở instance 5, và `OrderStatusPublisher` đẩy sự kiện vào Redis. Cả 6 instance đều nhận được, nhưng chỉ instance 2 (đang giữ kết nối của khách A) có emitter để gửi.

Ba lưu ý:

- **Redis Pub/Sub không lưu message.** Instance nào đang khởi động lại sẽ lỡ sự kiện. Ở đây điều đó chấp nhận được, vì khi trình duyệt kết nối lại, endpoint gửi ngay trạng thái hiện tại (mục 4.2).
- **Cần bảo đảm không mất sự kiện** thì dùng Redis Streams hoặc Kafka.
- **Chỉ gọi `publish` sau khi transaction đã commit**, ví dụ trong `@TransactionalEventListener`. Nếu không, có thể thông báo một trạng thái mà sau đó lại bị rollback.

### 4.5 Thông báo cho nhân viên bằng STOMP

Nhân viên chăm sóc khách hàng vừa cần nhận khiếu nại mới, vừa cần trả lời chat. Đây là giao tiếp hai chiều, nên dùng WebSocket với STOMP.

Cấu hình dưới đây khai báo endpoint kết nối và broker. Để ý `setAllowedOrigins` và các tiền tố đích.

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

Để gửi thông báo, dùng `SimpMessagingTemplate`. Đoạn code dưới đây làm hai việc: gửi tới hàng đợi riêng của nhân viên được phân công, và phát cho cả nhóm.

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

`convertAndSendToUser` dựa vào `Principal` được gắn với phiên WebSocket lúc handshake (lấy từ Spring Security).

Lưu ý với nhiều instance: simple broker chỉ đưa thông báo tới người đang kết nối vào **cùng instance**. Khi chạy nhiều instance, hãy bật broker relay như dòng comment trong cấu hình để RabbitMQ phân phối, hoặc kết hợp fan-out như mục 4.4.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây thường chỉ lộ ra trên môi trường thật, nơi có proxy, nhiều instance và hàng nghìn kết nối.

### 5.1 Proxy gom response, sự kiện tới trễ hoặc dồn cục

- **Triệu chứng:** local chạy tốt; lên môi trường thật, sự kiện tới trễ vài chục giây, hoặc nhiều sự kiện tới dồn cùng lúc.
- **Nguyên nhân:** nginx (và một số proxy, CDN) mặc định **buffer** response, tức gom lại rồi mới gửi cho client. Nén gzip cũng có thể giữ dữ liệu lại chờ đủ một khối.
- **Cách phát hiện:** dùng `curl -N` gọi thẳng vào instance thì sự kiện tới ngay; gọi qua proxy thì không.
- **Cách sửa:**
  - đặt header `X-Accel-Buffering: no` (nginx hiểu header này), hoặc `proxy_buffering off` cho đường dẫn SSE;
  - tắt nén cho `text/event-stream`;
  - với WebSocket qua nginx, cần `proxy_http_version 1.1` cùng header `Upgrade` và `Connection "upgrade"`.

### 5.2 Rò rỉ emitter và bộ nhớ tăng dần

- **Triệu chứng:** heap tăng đều theo ngày, số emitter trong registry lớn hơn nhiều so với số người đang online.
- **Nguyên nhân:** không đăng ký `onCompletion`/`onTimeout`/`onError`, hoặc không xử lý lỗi khi `send`. Emitter của những client đã rời đi vẫn nằm lại trong map.
- **Cách phát hiện:** thêm một metric dạng gauge đếm số emitter; heap dump thấy hàng nghìn object `SseEmitter`.
- **Cách sửa:** luôn đăng ký đủ ba callback; đóng emitter khi `send` lỗi; gửi heartbeat để phát hiện kết nối chết sớm; đặt timeout hữu hạn.

### 5.3 Giới hạn 6 kết nối trên HTTP/1.1

- **Triệu chứng:** khách mở 6 tab ShopNow thì tab thứ 7 bị treo; mọi request khác, kể cả API thường, cũng phải chờ.
- **Nguyên nhân:** trên HTTP/1.1, trình duyệt giới hạn khoảng 6 kết nối đồng thời tới một domain. Mỗi tab giữ một kết nối SSE, dần chiếm hết suất.
- **Cách phát hiện:** tab Network của DevTools cho thấy request ở trạng thái "Stalled" hoặc "Pending".
- **Cách sửa:**
  - phục vụ qua HTTP/2, vốn cho nhiều luồng trên một kết nối;
  - gộp mọi loại sự kiện của người dùng vào **một** kết nối SSE, thay vì mỗi tính năng một kết nối;
  - cân nhắc chia sẻ một kết nối giữa các tab.

### 5.4 Thông báo không tới khi chạy nhiều instance

- **Triệu chứng:** khách thỉnh thoảng không nhận được cập nhật. Với n instance, tỉ lệ thất bại khoảng (n−1)/n.
- **Nguyên nhân:** sự kiện phát sinh ở một instance không giữ kết nối, như mục 3.4; hoặc dùng simple broker của STOMP trên nhiều instance.
- **Cách phát hiện:** lỗi chỉ xảy ra khi có hơn một instance; log cho thấy instance phát sự kiện không có emitter nào cho đơn đó.
- **Cách sửa:** fan-out qua Redis Pub/Sub, Kafka hoặc broker relay; luôn test với ít nhất hai instance.

### 5.5 Deploy làm hàng nghìn client kết nối lại cùng lúc

- **Triệu chứng:** mỗi lần deploy, CPU và số kết nối tới database tăng vọt trong vài giây đầu.
- **Nguyên nhân:** instance dừng làm rơi mọi kết nối của nó. Tất cả trình duyệt kết nối lại gần như cùng lúc, và với mỗi kết nối, endpoint lại truy vấn trạng thái hiện tại.
- **Cách phát hiện:** biểu đồ request vào endpoint SSE có đỉnh nhọn trùng với thời điểm deploy.
- **Cách sửa:**
  - gửi trường `retry:` với giá trị ngẫu nhiên trong một khoảng, để trải đều thời điểm kết nối lại;
  - cache trạng thái hiện tại;
  - rolling deploy từng instance một.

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
**Câu trả lời tốt:**

- **Chọn SSE**, vì trạng thái đơn chỉ đi một chiều từ server xuống. SSE chạy trên HTTP thường, trình duyệt tự kết nối lại và gửi `Last-Event-ID`.
- **Trong Spring MVC dùng `SseEmitter`.** Request chuyển sang async, nên không giữ thread Tomcat.
- **Những việc phải làm kèm:** heartbeat để không bị load balancer cắt; tắt buffer ở proxy; dọn emitter khi hoàn tất, timeout hay lỗi; gửi trạng thái hiện tại ngay khi kết nối.
- **So với lựa chọn khác:** WebSocket chỉ cần khi có giao tiếp hai chiều như chat. Polling chấp nhận được nếu cập nhật thưa và ít người dùng.

**Câu trả lời bị trừ điểm:** "Dùng WebSocket cho mọi thứ realtime", hoặc không biết SSE.
:::

:::interview "Chạy 6 instance sau load balancer, làm sao thông báo tới đúng người dùng?"
**Câu trả lời tốt:**

- **Vấn đề:** kết nối của người dùng chỉ nằm ở một instance, còn sự kiện có thể phát sinh ở instance khác.
- **Cách giải:** tách phần phân phối ra một kênh chung. Instance phát sinh sự kiện đẩy vào kênh (Redis Pub/Sub; Kafka với consumer group riêng cho mỗi instance; hoặc broker relay RabbitMQ cho STOMP). Mọi instance đều nhận, và chỉ instance đang giữ kết nối mới gửi.
- **Vì sao sticky session không đủ:** vấn đề nằm ở nơi phát sinh sự kiện, không nằm ở nơi người dùng kết nối.
- **Nếu kênh không lưu message:** client phải lấy lại trạng thái hiện tại mỗi khi kết nối lại.

**Câu trả lời bị trừ điểm:** "Bật sticky session là xong".
:::

## Key takeaways

- Server chỉ cần đẩy xuống thì dùng SSE; cần giao tiếp hai chiều liên tục mới dùng WebSocket; polling cho cập nhật thưa.
- `SseEmitter` dùng Servlet async nên kết nối mở không giữ thread Tomcat; giới hạn là bộ nhớ và file descriptor.
- Luôn dọn emitter khi complete, timeout, lỗi; gửi heartbeat để không bị proxy cắt và phát hiện kết nối chết.
- Proxy phải tắt buffer cho SSE và hỗ trợ Upgrade cho WebSocket; HTTP/1.1 giới hạn khoảng 6 kết nối mỗi domain.
- Nhiều instance cần kênh fan-out (Redis, Kafka, broker relay); sticky session không giải quyết được.
- Khi kết nối (lại), gửi ngay trạng thái hiện tại để client không lỡ cập nhật trong lúc mất kết nối.
