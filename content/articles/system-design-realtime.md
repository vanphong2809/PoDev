---
id: art-system-design-realtime
slug: system-design-realtime
title: "Cập nhật thời gian thực trong system design: polling, SSE, WebSocket và fan-out qua nhiều server"
summary: "Đẩy cập nhật tới người dùng ngay khi có thay đổi: chọn polling, long polling, SSE hay WebSocket, giữ hàng trăm nghìn kết nối, đưa sự kiện tới đúng server qua pub/sub, heartbeat và lấy lại sự kiện bị lỡ."
topic: system-design
subtopic: "Nền tảng"
level: basic
readTimeMin: 31
tags: [realtime, sse, websocket, long-polling, pub-sub, fan-out]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-53, q-system-design-54]
relatedArticles: [system-design-scaling-basics, system-design-notification-system]
---

Khách muốn thấy đơn hàng chuyển từ "đang chuẩn bị" sang "đang giao" mà không phải bấm tải lại; nhân viên hỗ trợ muốn tin nhắn hiện ra ngay khi khách gõ; trang quản trị muốn thấy đơn mới xuất hiện trong ngày sale. Làm được việc này trên một server rất dễ. Làm được trên 10 server với 200.000 người đang mở app là một bài toán system design thật: giữ kết nối, đưa sự kiện tới đúng server đang giữ kết nối của người nhận, và không làm mất cập nhật khi kết nối rớt. Bài này đi qua các cách đẩy dữ liệu và kiến trúc để chúng chạy ở quy mô lớn.

## 1. Tổng quan: cập nhật thời gian thực là gì và tại sao khó ở quy mô lớn

Mục này trả lời: HTTP thông thường thiếu gì, có những cách nào để server "đẩy" dữ liệu, và khi nào thật sự cần thời gian thực.

### 1.1 Vấn đề cần giải quyết

Trang "theo dõi đơn hàng" của **ShopNow** lúc đầu dùng JavaScript gọi `GET /orders/42/status` mỗi 3 giây. Ba vấn đề xuất hiện khi lượng người dùng tăng:

- **Lãng phí tải:** 200.000 khách đang mở trang theo dõi tạo khoảng 67.000 request mỗi giây (200.000 / 3), trong khi trạng thái đơn chỉ đổi vài lần trong cả ngày. Hơn 99% request trả về "không có gì mới" nhưng vẫn đi qua gateway, xác thực, và truy vấn database.
- **Vẫn chậm:** trạng thái đổi ngay sau một lần hỏi thì khách phải chờ gần 3 giây mới thấy. Giảm xuống 1 giây là gấp ba lần tải.
- **Thử chuyển sang WebSocket thì gặp lỗi mới:** đội viết một server WebSocket, chạy 6 instance. Khách kết nối vào instance 2, nhưng sự kiện "đơn 42 đang giao" được service giao vận gửi tới instance 5. Instance 5 không có kết nối của khách đó, sự kiện mất. Kết nối cũng hay tự đóng sau đúng 60 giây không có dữ liệu.

### 1.2 Cập nhật thời gian thực là gì

HTTP thông thường theo mô hình **client hỏi, server trả lời**: server không thể tự gửi gì cho client nếu client không hỏi. **Cập nhật thời gian thực** (real-time update) là các kỹ thuật cho phép server gửi dữ liệu tới client **ngay khi có thay đổi**, với độ trễ cỡ dưới một giây.

Bốn kỹ thuật chính, từ đơn giản tới mạnh:

- **Short polling:** client hỏi định kỳ (mỗi N giây).
- **Long polling:** client hỏi, server **giữ request** cho tới khi có dữ liệu mới (hoặc hết thời gian chờ) rồi mới trả lời; client hỏi lại ngay.
- **Server-Sent Events (SSE):** client mở **một** kết nối HTTP; server gửi sự kiện xuống theo dòng chảy văn bản (`text/event-stream`), kết nối mở lâu dài. Một chiều: server tới client.
- **WebSocket:** client và server **nâng cấp** một kết nối HTTP thành kênh hai chiều, gửi khung dữ liệu theo cả hai hướng bất cứ lúc nào.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới việc chờ món ở nhà hàng:

- Short polling giống cứ 3 phút lại ra quầy hỏi "món của tôi xong chưa". Phiền cho cả hai bên.
- Long polling giống ra quầy hỏi rồi **đứng chờ ở đó** tới khi món xong, nhận món, rồi lại đứng chờ món tiếp theo.
- SSE giống nhà hàng đưa bạn một **máy rung**: bạn về chỗ ngồi, khi có món nhà hàng gọi qua máy. Chỉ một chiều: bạn không nói được gì qua máy rung.
- WebSocket giống có **bộ đàm** với bếp: hai bên nói chuyện bất cứ lúc nào.

Phép so sánh đúng ở chỗ ai chủ động và theo chiều nào. Nó thiếu một điều quan trọng ở quy mô lớn: nhà hàng có 10 quầy, máy rung của bạn được đăng ký ở quầy 2, nhưng món lại xong ở bếp nối với quầy 5. Phải có cách để quầy 5 báo cho quầy 2. Đó là bài toán **fan-out** ở mục 3.3.

**Vị trí trong hệ thống.**

```text
 App/trình duyệt ══ kết nối giữ lâu (SSE/WebSocket) ══▶ Realtime gateway (nhiều instance)
                                                           ▲   giữ map: userId → kết nối
                                                           │ subscribe
 OrderService / DeliveryService ──publish "đơn 42 đổi"──▶ Pub/Sub (Redis, Kafka)
                                                           │
                       Realtime gateway instance đang giữ kết nối của chủ đơn 42 → gửi xuống
```

### 1.3 Dùng để làm gì

- **Theo dõi trạng thái:** đơn hàng, giao hàng, tiến độ job xuất báo cáo, thanh toán đang xử lý.
- **Chat:** khách với nhân viên hỗ trợ, người mua với người bán.
- **Bảng điều khiển trực tiếp:** đơn mới trong ngày sale, số người đang xem sản phẩm.
- **Cộng tác:** nhiều người cùng sửa một tài liệu, một bảng giá.
- **Giá và tồn kho thay đổi nhanh:** đấu giá, flash sale "còn 12 suất".

### 1.4 Vì sao chọn cách nào (và khi nào không cần thời gian thực)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Short polling | Đơn giản nhất, chạy qua mọi proxy, không giữ kết nối | Lãng phí tải; độ trễ bằng chu kỳ hỏi | Dữ liệu đổi chậm, ít người xem, chấp nhận trễ vài chục giây |
| Long polling | Gần thời gian thực, chỉ dùng HTTP thường | Mỗi sự kiện tốn một request mới; khó với nhiều sự kiện liên tiếp | Môi trường không hỗ trợ SSE/WebSocket |
| **SSE** | HTTP thường, tự kết nối lại, có `Last-Event-ID`, dễ qua proxy | Một chiều; trình duyệt giới hạn 6 kết nối mỗi domain với HTTP/1.1 | Server đẩy cập nhật, client ít khi gửi |
| **WebSocket** | Hai chiều, độ trễ thấp, ít overhead mỗi tin | Giao thức riêng, cần proxy/LB hỗ trợ, tự lo kết nối lại và xác nhận | Chat, cộng tác, game, client gửi nhiều |
| Push notification (APNs, FCM) | Tới được khi app đã đóng | Không đảm bảo, độ trễ thay đổi, giới hạn nội dung | App mobile ở nền |

**Khi nào không cần thời gian thực:**

- **Người dùng không ngồi nhìn màn hình chờ:** email xác nhận, báo cáo tuần. Thông báo hoặc email là đủ.
- **Dữ liệu đổi chậm hơn nhiều so với chu kỳ polling hợp lý:** trạng thái giao hàng đổi vài giờ một lần thì polling mỗi 30 giây khi trang đang mở là đủ và rẻ hơn nhiều so với vận hành một hệ thống kết nối giữ lâu.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Scale dọc, scale ngang và load balancer](system-design-scaling-basics) (load balancer, service stateless). Bài [Case study hệ thống thông báo](system-design-notification-system) bổ trợ cho phần push notification.

- **Mục 2**: thuật ngữ và mô hình tư duy "kết nối là trạng thái".
- **Mục 3**: từng kỹ thuật hoạt động thế nào trên đường truyền, giữ nhiều kết nối tốn gì, fan-out qua pub/sub tới đúng server, heartbeat và load balancer, kết nối lại và lấy sự kiện bị lỡ.
- **Mục 4**: SSE theo dõi đơn hàng cho ShopNow, fan-out bằng Redis pub/sub, lấy lại sự kiện bị lỡ, xác thực kết nối, cấu hình load balancer, ước lượng sức chứa.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn được kỹ thuật phù hợp, thiết kế được đường đi của sự kiện tới đúng người dùng trên nhiều server, và không làm mất cập nhật khi kết nối rớt.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy về kết nối giữ lâu.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Persistent connection** | Kết nối mở lâu dài giữa client và server | Một kết nối SSE mở suốt lúc trang đang xem |
| **`text/event-stream`** | Định dạng của SSE: các dòng `event:`, `data:`, `id:` | `id: 17\ndata: {"status":"SHIPPING"}\n\n` |
| **`Last-Event-ID`** | Header trình duyệt tự gửi khi kết nối lại SSE, chứa id sự kiện cuối đã nhận | `Last-Event-ID: 17` |
| **Upgrade / 101** | Bắt tay WebSocket: request HTTP xin nâng cấp, server trả `101 Switching Protocols` | `Upgrade: websocket` |
| **Frame** | Đơn vị dữ liệu của WebSocket | Frame text, ping, pong, close |
| **Fan-out** | Đưa một sự kiện tới nhiều người nhận hoặc nhiều server | Sự kiện đơn 42 tới 3 thiết bị của chủ đơn |
| **Pub/sub** | Bên phát gửi tới một kênh, mọi bên đăng ký kênh nhận được | Redis `PUBLISH`/`SUBSCRIBE` |
| **Heartbeat** | Tin nhỏ gửi định kỳ để giữ kết nối và phát hiện kết nối chết | Comment SSE `: ping` mỗi 25 giây |
| **Idle timeout** | Thời gian load balancer/proxy đóng kết nối không có dữ liệu | AWS ALB mặc định 60 giây |
| **Presence** | Trạng thái "đang trực tuyến" của người dùng | Nhân viên hỗ trợ đang online |

**Mô hình tư duy: kết nối là trạng thái.**

```text
 Request thường (stateless):   bất kỳ server nào cũng trả lời được → load balancer chia tự do
 Kết nối giữ lâu (stateful):   chỉ server đang giữ kết nối mới gửi được xuống client
        │
        ├─ Hệ quả 1: phải biết user X đang được giữ ở server nào (hoặc phát cho mọi server)
        ├─ Hệ quả 2: server chết = mọi kết nối trên nó rớt cùng lúc → client kết nối lại hàng loạt
        └─ Hệ quả 3: kênh realtime có thể rớt bất cứ lúc nào → không phải nguồn sự thật;
                     client phải lấy lại được những gì đã lỡ
```

Mọi quyết định kiến trúc trong bài đều xuất phát từ ba hệ quả này.

## 3. Cơ chế hoạt động

Mục này đi qua năm cơ chế: từng kỹ thuật trên đường truyền, chi phí giữ kết nối, fan-out tới đúng server, heartbeat và load balancer, kết nối lại và sự kiện bị lỡ.

### 3.1 Bốn kỹ thuật trên đường truyền

**Short polling:** mỗi lần hỏi là một request đầy đủ (header, cookie, xác thực, truy vấn). Chi phí tỉ lệ với **số người × tần suất hỏi**, không phụ thuộc dữ liệu có đổi hay không.

**Long polling:**

1. Client gửi `GET /orders/42/updates?after=17`.
2. Server không trả lời ngay; nó chờ cho tới khi có sự kiện mới sau id 17, hoặc hết thời gian chờ (ví dụ 25 giây).
3. Có sự kiện: trả về ngay. Hết giờ: trả 204 (hoặc danh sách rỗng).
4. Client gửi request tiếp theo ngay lập tức.

Độ trễ gần bằng 0, nhưng mỗi sự kiện vẫn tốn một chu kỳ request mới, và server phải giữ request đang chờ (một thread nếu dùng servlet đồng bộ).

**SSE:**

1. Client (JavaScript `EventSource`) gửi `GET /events` với `Accept: text/event-stream`.
2. Server trả `200` với `Content-Type: text/event-stream` và **không đóng** response.
3. Mỗi khi có sự kiện, server ghi một khối văn bản rồi `flush`:

```text
id: 18
event: order-status
data: {"orderId":42,"status":"SHIPPING"}

```

4. Dòng trống kết thúc một sự kiện. Dòng bắt đầu bằng `:` là comment, trình duyệt bỏ qua (dùng làm heartbeat).
5. Kết nối rớt: trình duyệt **tự kết nối lại** sau vài giây (server chỉnh được bằng dòng `retry:`), gửi kèm header `Last-Event-ID: 18`.

Với HTTP/1.1, trình duyệt chỉ mở tối đa 6 kết nối đồng thời tới một domain; mở SSE ở 7 tab là tab thứ 7 bị treo. HTTP/2 gộp nhiều luồng vào một kết nối nên giới hạn này gần như biến mất.

**WebSocket:**

1. Client gửi request HTTP có `Upgrade: websocket`, `Connection: Upgrade`, `Sec-WebSocket-Key`.
2. Server trả `101 Switching Protocols`; từ đây kết nối TCP không còn là HTTP.
3. Hai bên gửi **frame** theo cả hai chiều: text, binary, ping/pong (kiểm tra sống), close.
4. Kết nối rớt: **không** có cơ chế tự kết nối lại hay `Last-Event-ID`; client và server tự lo.

**Hệ quả thực tế:** SSE cho "server đẩy, client nghe" với ít code nhất và chạy qua hạ tầng HTTP sẵn có; WebSocket cho tương tác hai chiều nhiều, đổi lại tự lo kết nối lại và xác nhận.

### 3.2 Giữ hàng trăm nghìn kết nối tốn gì

Một kết nối SSE/WebSocket đang mở mà không có dữ liệu gần như không tốn CPU, nhưng tốn ba thứ:

1. **File descriptor** của hệ điều hành: mỗi kết nối một cái. Giới hạn `ulimit -n` phải đủ lớn (ví dụ 200.000 kết nối cần nhiều hơn 200.000).
2. **Bộ nhớ:** buffer của socket trong kernel và object của ứng dụng cho mỗi kết nối, cỡ vài KB tới vài chục KB tuỳ cấu hình (số liệu minh hoạ). 100.000 kết nối × 20 KB ≈ 2 GB.
3. **Thread** nếu dùng mô hình một thread chờ cho mỗi kết nối. Servlet đồng bộ truyền thống giữ một thread cho mỗi request đang mở; 100.000 kết nối là 100.000 thread, không khả thi với platform thread.

Vì vậy server giữ kết nối thường dùng **I/O không chặn**: Netty, Spring WebFlux, hoặc Servlet async (`SseEmitter` của Spring MVC trả thread về pool ngay, chỉ giữ object kết nối). Với Java 21, virtual thread cũng làm mô hình "một thread mỗi kết nối" khả thi hơn vì thread chờ I/O gần như không tốn tài nguyên hệ điều hành.

Chi phí lớn nhất thường không phải lúc kết nối nằm yên mà lúc **cả loạt kết nối cùng tới**: một server giữ 50.000 kết nối bị khởi động lại, 50.000 client cùng kết nối lại trong vài giây, mỗi kết nối cần bắt tay TLS và xác thực. Đây là "thundering herd" của realtime.

**Hệ quả thực tế:** tách phần giữ kết nối thành service riêng (realtime gateway) dùng I/O không chặn, ước lượng bộ nhớ và file descriptor theo số kết nối đồng thời, và cho client kết nối lại với độ trễ ngẫu nhiên.

### 3.3 Fan-out: đưa sự kiện tới đúng server

Đây là lỗi thứ ba của ShopNow ở mục 1.1. Sơ đồ dưới đây theo sự kiện "đơn 42 đang giao" từ service giao vận tới điện thoại của khách, khi realtime gateway có nhiều instance.

```flow
title: Fan-out sự kiện qua Redis pub/sub tới đúng gateway
actors: DeliveryService, Redis pub/sub, Gateway 2, Điện thoại khách
Điện thoại khách -> Gateway 2: GET /events (SSE), xác thực: user 1001 | Load balancer chọn ngẫu nhiên một gateway.
Gateway 2 -> Gateway 2: ghi nhớ kết nối của user 1001 | Gateway 2 là gateway đang giữ kết nối của khách.
Gateway 2 -> Redis pub/sub: SUBSCRIBE user:1001 | Chỉ gateway đang giữ kết nối của user 1001 đăng ký kênh này.
DeliveryService -> DeliveryService: đơn 42 (của user 1001) chuyển sang SHIPPING, lưu DB
DeliveryService -> Redis pub/sub: PUBLISH user:1001 {"orderId":42,"status":"SHIPPING","eventId":18} | Không cần biết gateway nào giữ kết nối.
Redis pub/sub -> Gateway 2: message trên kênh user:1001 | Gateway khác không đăng ký kênh này nên không nhận.
Gateway 2 -> Điện thoại khách: id: 18, data: {...} | Ghi vào kết nối SSE và flush.
note: Không có gateway nào đăng ký kênh (khách không mở app): message bị bỏ, khách xem trạng thái từ DB khi mở lại
```

Có ba cách định tuyến sự kiện:

1. **Phát cho mọi gateway** (broadcast): mọi gateway nghe một kênh chung, gateway nào có kết nối của người nhận thì gửi, các gateway khác bỏ qua. Đơn giản; nhưng mỗi gateway phải xử lý **mọi** sự kiện của cả hệ thống, chi phí tăng theo số gateway × số sự kiện.
2. **Kênh theo người dùng** (như sơ đồ): gateway chỉ đăng ký kênh của những người dùng đang kết nối vào nó. Redis pub/sub xử lý tốt hàng chục nghìn kênh; số đăng ký bằng số người đang kết nối.
3. **Bảng định tuyến:** lưu `userId → gatewayId` trong Redis khi kết nối, bên phát tra bảng rồi gửi thẳng tới đúng gateway. Hiệu quả nhất, nhưng phải giữ bảng đúng khi gateway chết.

Các bước khi một người dùng có nhiều thiết bị (điện thoại và laptop) kết nối vào hai gateway khác nhau: cả hai gateway cùng đăng ký kênh `user:1001`, nên cả hai nhận và gửi xuống thiết bị của mình. Fan-out theo người dùng tự nhiên hỗ trợ nhiều thiết bị.

Redis pub/sub là **fire-and-forget**: message chỉ tới những ai đang đăng ký đúng lúc đó, không lưu lại. Nếu gateway vừa khởi động lại và chưa kịp đăng ký, message mất. Đó là lý do mục 3.5 cần thiết. Muốn lưu lại và phát lại, dùng Redis Streams hoặc Kafka, đổi lại phức tạp hơn.

**Hệ quả thực tế:** realtime gateway phải có một lớp pub/sub ở giữa; bên phát chỉ biết "gửi cho user X", không biết server nào giữ kết nối.

### 3.4 Heartbeat, idle timeout và load balancer

Lỗi "kết nối tự đóng sau đúng 60 giây" của ShopNow đến từ **idle timeout**: load balancer và proxy đóng kết nối không có dữ liệu đi qua sau một khoảng thời gian (AWS ALB mặc định 60 giây, Nginx `proxy_read_timeout` mặc định 60 giây).

Heartbeat giải quyết hai việc:

1. **Giữ kết nối:** server gửi một tin nhỏ định kỳ ngắn hơn idle timeout nhỏ nhất trên đường đi (ví dụ mỗi 25 giây khi idle timeout là 60 giây). Với SSE là một dòng comment `: ping`; với WebSocket là frame ping.
2. **Phát hiện kết nối chết:** khi điện thoại mất sóng, TCP có thể không báo đóng trong nhiều phút. Ghi heartbeat thất bại (hoặc không nhận pong) là dấu hiệu để server dọn kết nối và huỷ đăng ký kênh.

Cấu hình đường đi cần kiểm tra:

| Thành phần | Cần làm |
|---|---|
| Load balancer | Hỗ trợ WebSocket (upgrade) hoặc không đệm response SSE; idle timeout lớn hơn chu kỳ heartbeat |
| Nginx (nếu có) | `proxy_buffering off` cho SSE; `proxy_http_version 1.1` và header `Upgrade`/`Connection` cho WebSocket; `proxy_read_timeout` đủ dài |
| CDN | Nhiều CDN đệm hoặc cắt response dài; thường cho đường realtime đi thẳng, không qua CDN |
| Ứng dụng | Timeout của `SseEmitter` (Spring MVC) hoặc async timeout đủ dài, hoặc không giới hạn kèm dọn dẹp chủ động |

**Hệ quả thực tế:** chu kỳ heartbeat phải ngắn hơn idle timeout **nhỏ nhất** trên toàn đường đi; kiểm tra đường đi thật (qua load balancer, proxy) chứ không chỉ chạy thử trên localhost.

### 3.5 Kết nối lại và sự kiện bị lỡ

Kết nối realtime **sẽ** rớt: điện thoại chuyển từ Wi-Fi sang 4G, laptop ngủ, gateway được deploy lại. Thiết kế đúng coi kênh realtime là **thông báo nhanh**, không phải nguồn sự thật:

1. Mỗi sự kiện có một **id tăng dần** theo người dùng (hoặc theo đơn hàng), hoặc client nhớ thời điểm/phiên bản cuối đã thấy.
2. Khi kết nối lại, client gửi id cuối đã nhận (SSE tự gửi `Last-Event-ID`; WebSocket tự gửi trong tin đầu tiên).
3. Server **lấy từ nơi lưu bền** (bảng sự kiện, hoặc trạng thái hiện tại trong database) những gì client đã lỡ và gửi trước, rồi mới gửi sự kiện mới.
4. Nếu đã lỡ quá nhiều (quá thời gian lưu sự kiện), server báo client tải lại toàn bộ trạng thái bằng API thường.

Thêm vào đó, client nên kết nối lại với **độ trễ tăng dần kèm ngẫu nhiên** (1 giây, 2 giây, 4 giây... cộng jitter), để 50.000 client của một gateway vừa khởi động lại không cùng kết nối lại trong một giây.

**Hệ quả thực tế:** trạng thái thật luôn lấy từ database qua API thường; kênh realtime chỉ giúp hiển thị nhanh hơn. Người dùng mở lại app luôn thấy đúng trạng thái, kể cả khi mọi sự kiện realtime đã mất.

## 4. Sử dụng trong thực tế

Mục này dựng tính năng theo dõi đơn hàng thời gian thực cho ShopNow. Code dùng Java 21, Spring Boot 3.x (Spring MVC với `SseEmitter`), Spring Data Redis cho pub/sub. Chủ đề Spring có bài riêng so sánh SSE và WebSocket ở mức framework; bài này tập trung vào kiến trúc nhiều instance.

### 4.1 Chọn kỹ thuật cho từng tính năng

Bối cảnh: ShopNow có ba nhu cầu thời gian thực.

| Tính năng | Chiều dữ liệu | Tần suất | Chọn | Lý do |
|---|---|---|---|---|
| Theo dõi đơn hàng | Server → client | Vài lần mỗi đơn | SSE | Một chiều, tự kết nối lại, `Last-Event-ID` |
| Chat khách với hỗ trợ | Hai chiều | Liên tục khi chat | WebSocket | Client gửi nhiều, cần độ trễ thấp hai chiều |
| Tiến độ job xuất báo cáo | Server → client | Mỗi vài giây trong vài phút | Polling 5 giây | Ít người dùng (admin), ngắn hạn, không đáng thêm kết nối giữ lâu |
| App ở nền, đơn đang giao | Server → điện thoại | Vài lần | Push notification | App không giữ kết nối khi ở nền |

### 4.2 Endpoint SSE trên realtime gateway

Bối cảnh: mỗi người dùng đăng nhập mở một kết nối SSE; gateway giữ map từ user tới các kết nối của họ.

```java
import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
class EventStreamController {
    private final ConnectionRegistry registry;
    private final MissedEventService missed;

    EventStreamController(ConnectionRegistry registry, MissedEventService missed) {
        this.registry = registry;
        this.missed = missed;
    }

    @GetMapping(path = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter stream(@AuthenticationPrincipal ShopUser user,
                      @RequestHeader(value = "Last-Event-ID", required = false) Long lastEventId) throws IOException {
        SseEmitter emitter = new SseEmitter(0L);                 // không tự hết hạn; dọn bằng heartbeat
        registry.add(user.id(), emitter);                        // đăng ký kênh user:<id> nếu là kết nối đầu tiên
        emitter.onCompletion(() -> registry.remove(user.id(), emitter));
        emitter.onTimeout(() -> registry.remove(user.id(), emitter));
        emitter.onError(e -> registry.remove(user.id(), emitter));

        emitter.send(SseEmitter.event().reconnectTime(3_000).comment("connected"));  // retry: 3000
        if (lastEventId != null) {
            for (var e : missed.after(user.id(), lastEventId)) {                    // gửi bù những gì đã lỡ
                emitter.send(SseEmitter.event().id(String.valueOf(e.id())).name(e.type()).data(e.json()));
            }
        }
        return emitter;
    }
}
```

Các quyết định:

- **`SseEmitter(0L)`**: không giới hạn thời gian; kết nối chết được phát hiện bằng heartbeat (mục 4.4). `SseEmitter` chạy trên Servlet async, nên thread Tomcat được trả về pool, không bị giữ suốt thời gian kết nối.
- **Gửi bù trước khi trả emitter về**: client kết nối lại nhận ngay các sự kiện đã lỡ (mục 3.5).
- **`reconnectTime(3_000)`**: báo trình duyệt chờ 3 giây trước khi kết nối lại; client tự thêm jitter nếu dùng thư viện riêng.
- **Xác thực ở lúc mở kết nối**: `EventSource` của trình duyệt không cho tự đặt header `Authorization`; dùng cookie phiên (HttpOnly, SameSite) hoặc một token ngắn hạn trong query string dành riêng cho kết nối realtime, không dùng access token dài hạn trong URL (URL hay bị ghi vào log).

Phía trình duyệt chỉ cần vài dòng:

```javascript
const source = new EventSource("/events", { withCredentials: true });
source.addEventListener("order-status", (e) => {
  const update = JSON.parse(e.data);       // {orderId, status}
  renderOrderStatus(update);
});
// Trình duyệt tự kết nối lại và tự gửi Last-Event-ID
```

### 4.3 Fan-out bằng Redis pub/sub

Bối cảnh: sửa lỗi thứ ba. `ConnectionRegistry` đăng ký kênh `user:<id>` trên Redis khi user có kết nối đầu tiên tới gateway này, và huỷ khi kết nối cuối cùng đóng.

```java
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Component
class ConnectionRegistry implements MessageListener {
    private final ConcurrentHashMap<Long, Set<SseEmitter>> byUser = new ConcurrentHashMap<>();
    private final RedisMessageListenerContainer container;

    ConnectionRegistry(RedisMessageListenerContainer container) { this.container = container; }

    void add(long userId, SseEmitter emitter) {
        byUser.compute(userId, (id, set) -> {
            if (set == null) {
                set = ConcurrentHashMap.newKeySet();
                container.addMessageListener(this, new ChannelTopic("user:" + id));   // kết nối đầu tiên: subscribe
            }
            set.add(emitter);
            return set;
        });
    }

    void remove(long userId, SseEmitter emitter) {
        byUser.computeIfPresent(userId, (id, set) -> {
            set.remove(emitter);
            if (set.isEmpty()) {
                container.removeMessageListener(this, new ChannelTopic("user:" + id));  // kết nối cuối: unsubscribe
                return null;
            }
            return set;
        });
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        long userId = Long.parseLong(new String(message.getChannel()).substring("user:".length()));
        RealtimeEvent e = RealtimeEvent.parse(message.getBody());
        for (SseEmitter emitter : byUser.getOrDefault(userId, Set.of())) {
            try {
                emitter.send(SseEmitter.event().id(String.valueOf(e.id())).name(e.type()).data(e.json()));
            } catch (Exception ex) {
                remove(userId, emitter);                  // kết nối đã chết: dọn
            }
        }
    }
}
```

Bên phát (service giao vận, service đơn hàng) chỉ cần lưu sự kiện rồi publish:

```java
@TransactionalEventListener                                     // chỉ phát khi trạng thái đã commit
void onOrderStatusChanged(OrderStatusChanged e) {
    long eventId = userEvents.append(e.customerId(), "order-status", e.toJson());   // lưu bền để gửi bù
    redis.convertAndSend("user:" + e.customerId(),
            RealtimeEvent.of(eventId, "order-status", e.toJson()).serialize());
}
```

Các quyết định:

- **Lưu trước, publish sau**: `userEvents.append` ghi sự kiện vào bảng (hoặc Redis Stream có giới hạn độ dài) để gửi bù khi kết nối lại. Publish thất bại hoặc không ai nghe thì client vẫn lấy lại được.
- **Phát sau khi commit**: không đẩy "đang giao" cho một thay đổi có thể bị rollback.
- **Một subscribe cho mỗi user trên mỗi gateway**, không phải mỗi kết nối: nhiều tab của cùng một người chỉ tốn một đăng ký.

Redis pub/sub gửi mọi message qua kết nối subscribe của mỗi gateway; với hàng trăm nghìn sự kiện mỗi giây, theo dõi CPU của Redis và độ trễ của listener. Redis Cluster có "sharded pub/sub" (`SSUBSCRIBE`, Redis 7) để chia tải pub/sub theo slot.

**Cách kiểm chứng:** chạy 2 instance gateway sau load balancer, mở SSE tới instance 1, publish sự kiện từ một service bất kỳ, khẳng định client nhận được; dừng instance 1, client kết nối lại vào instance 2 kèm `Last-Event-ID`, khẳng định nhận đủ sự kiện phát ra trong lúc mất kết nối.

### 4.4 Heartbeat và dọn kết nối chết

Bối cảnh: sửa lỗi kết nối tự đóng sau 60 giây và phát hiện điện thoại đã mất sóng.

```java
import org.springframework.scheduling.annotation.Scheduled;

@Scheduled(fixedRate = 25_000)                         // ngắn hơn idle timeout 60 s của load balancer
void heartbeat() {
    registry.forEachConnection((userId, emitter) -> {
        try {
            emitter.send(SseEmitter.event().comment("ping"));   // dòng ": ping", trình duyệt bỏ qua
        } catch (Exception e) {
            registry.remove(userId, emitter);                    // ghi thất bại: kết nối đã chết
        }
    });
}
```

Ở đây `@Scheduled` chạy trên **mỗi** instance gateway là đúng ý: mỗi gateway gửi heartbeat cho kết nối của chính nó (khác với job nghiệp vụ cần chạy đúng một lần).

Cấu hình Nginx nếu có Nginx trên đường đi:

```text
location /events {
    proxy_pass http://realtime_gateway;
    proxy_http_version 1.1;
    proxy_set_header Connection "";
    proxy_buffering off;              # không đệm: sự kiện đi xuống ngay
    proxy_read_timeout 1h;            # kết nối dài; heartbeat vẫn chạy mỗi 25 s
}
```

Với WebSocket, thêm `proxy_set_header Upgrade $http_upgrade;` và `proxy_set_header Connection "upgrade";`.

### 4.5 Ước lượng sức chứa

Bối cảnh: ngày 11/11, dự kiến 300.000 người cùng mở app (số liệu minh hoạ).

```text
Kết nối đồng thời:   300.000 (giả sử mỗi người 1 kết nối, có người nhiều thiết bị → làm tròn 350.000)
Bộ nhớ mỗi kết nối:  ~ 30 KB (buffer + object ứng dụng, đo trên môi trường thật)
Tổng bộ nhớ:         350.000 × 30 KB ≈ 10,5 GB
Mỗi instance:        giới hạn 50.000 kết nối, heap + buffer ~ 2 GB  → cần 7 instance, chạy 10 để dự phòng
Heartbeat:           350.000 / 25 s = 14.000 tin nhỏ mỗi giây trên toàn cụm
Sự kiện nghiệp vụ:   200.000 đơn × 5 lần đổi trạng thái / 24 h ≈ 12 sự kiện/giây trung bình, đỉnh gấp 20 ≈ 240/s
Kết nối lại khi một instance chết: 50.000 kết nối trong vài giây → cần jitter phía client
```

Ước lượng cho thấy phần tốn nhất là **giữ kết nối và heartbeat**, không phải sự kiện nghiệp vụ. Sức chứa thật phải đo bằng load test (công cụ như k6, Gatling mở hàng chục nghìn kết nối SSE/WebSocket), vì số byte mỗi kết nối phụ thuộc framework và cấu hình TLS.

### 4.6 Presence: ai đang online

Bối cảnh: khung chat hỗ trợ cần hiện "nhân viên đang trực tuyến".

Dùng khoá Redis có TTL, làm mới theo heartbeat:

```text
Khi kết nối và mỗi heartbeat:  SET presence:agent:77 "gw-2" EX 60
Khi đóng kết nối chủ động:       DEL presence:agent:77
Kiểm tra online:                 EXISTS presence:agent:77
```

Nếu gateway chết đột ngột, không ai xoá khoá, nhưng khoá tự hết hạn sau 60 giây: trạng thái "online" sai tối đa một phút, chấp nhận được với presence. Giá trị `gw-2` cũng chính là bảng định tuyến ở cách 3 của mục 3.3, nếu muốn gửi thẳng tới đúng gateway thay vì qua kênh pub/sub.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều chạy tốt trên máy cá nhân và chỉ lộ ra với nhiều instance, mạng thật và người dùng thật.

### 5.1 Sự kiện tới nhầm instance

- **Triệu chứng:** cập nhật thời gian thực chỉ thỉnh thoảng tới; tỉ lệ tới tỉ lệ nghịch với số instance gateway.
- **Nguyên nhân:** bên phát gửi sự kiện tới instance nó đang chạy hoặc một instance ngẫu nhiên, không phải instance giữ kết nối (mục 3.3).
- **Cách phát hiện:** test với từ 2 instance trở lên; log "không tìm thấy kết nối cho user X" ở gateway.
- **Cách sửa:** pub/sub theo kênh người dùng, broadcast cho mọi gateway, hoặc bảng định tuyến `userId → gateway`.

### 5.2 Kết nối bị cắt bởi idle timeout hoặc bị đệm

- **Triệu chứng:** kết nối tự đóng sau đúng 60 giây (hoặc một con số cố định); hoặc sự kiện tới thành từng cục sau một khoảng trễ dài.
- **Nguyên nhân:** load balancer/proxy có idle timeout ngắn hơn khoảng lặng; Nginx hoặc CDN đệm response SSE (mục 3.4).
- **Cách phát hiện:** đo thời gian sống của kết nối; so sánh thời điểm server ghi và client nhận.
- **Cách sửa:** heartbeat ngắn hơn idle timeout nhỏ nhất; tắt đệm (`proxy_buffering off`, header `X-Accel-Buffering: no`); không cho đường realtime đi qua CDN đệm.

### 5.3 Mất cập nhật khi kết nối lại

- **Triệu chứng:** khách mở lại app thấy trạng thái cũ cho tới khi tải lại trang; hỗ trợ nhận khiếu nại "app không cập nhật".
- **Nguyên nhân:** kênh realtime được coi là nguồn sự thật; sự kiện phát lúc client đang mất kết nối bị bỏ (Redis pub/sub không lưu).
- **Cách phát hiện:** test tắt mạng của client 1 phút trong lúc trạng thái đổi, rồi bật lại.
- **Cách sửa:** lưu sự kiện có id; gửi bù theo `Last-Event-ID`; khi lỡ quá nhiều, tải lại trạng thái từ API.

### 5.4 Kết nối lại hàng loạt làm sập hệ thống

- **Triệu chứng:** một instance gateway khởi động lại, ngay sau đó các instance khác và dịch vụ xác thực quá tải, lan thành sự cố lớn.
- **Nguyên nhân:** hàng chục nghìn client cùng kết nối lại ngay lập tức; mỗi kết nối cần bắt tay TLS, xác thực và gửi bù sự kiện (mục 3.2).
- **Cách phát hiện:** số kết nối mới mỗi giây và tải của dịch vụ xác thực ngay sau một lần deploy.
- **Cách sửa:** client kết nối lại với backoff và jitter; deploy gateway theo từng nhóm nhỏ, đóng kết nối từ từ (drain) thay vì đóng hết một lúc; giới hạn tốc độ kết nối mới ở gateway.

:::pitfall Giữ kết nối bằng servlet đồng bộ
Viết endpoint SSE bằng vòng lặp `while (true) { write(); Thread.sleep(); }` trên servlet đồng bộ giữ một platform thread cho mỗi kết nối. Với pool 200 thread mặc định của Tomcat, người dùng thứ 201 không gọi được bất kỳ API nào khác. Dùng `SseEmitter` (Servlet async), WebFlux, hoặc virtual thread, và tách realtime gateway khỏi service API thường.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại cách chọn kỹ thuật và kiến trúc fan-out.

**Chọn kỹ thuật:**

| Tiêu chí | Short polling | Long polling | SSE | WebSocket |
|---|---|---|---|---|
| Độ trễ | Bằng chu kỳ hỏi | Gần 0 | Gần 0 | Gần 0 |
| Chiều | Client hỏi | Client hỏi | Server → client | Hai chiều |
| Tải khi không có gì mới | Cao | Thấp | Rất thấp (heartbeat) | Rất thấp (ping) |
| Tự kết nối lại, lấy sự kiện lỡ | Không cần | Tự làm | Có sẵn (`Last-Event-ID`) | Tự làm |
| Hạ tầng | Mọi thứ | Mọi thứ | HTTP, cần tắt đệm | Cần hỗ trợ upgrade |

**Chọn cách fan-out:**

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Broadcast tới mọi gateway | Đơn giản nhất | Mỗi gateway xử lý mọi sự kiện | Ít gateway, ít sự kiện |
| Kênh theo người dùng (Redis pub/sub) | Mỗi gateway chỉ nhận sự kiện của người nó giữ | Số kênh lớn; pub/sub không lưu | Phổ biến nhất |
| Bảng định tuyến userId → gateway | Gửi thẳng, ít tải nhất | Phải giữ bảng đúng khi gateway chết | Quy mô rất lớn |
| Stream bền (Redis Streams, Kafka) | Phát lại được | Phức tạp hơn, độ trễ cao hơn một chút | Cần không mất sự kiện ở tầng realtime |

**Cây quyết định nhanh:**

```text
Người dùng có đang nhìn màn hình chờ cập nhật không?
├─ Không                                     → email / push notification
└─ Có
    ├─ Dữ liệu đổi chậm, ít người xem         → polling vừa phải (15–60 s)
    ├─ Server đẩy, client ít gửi             → SSE
    └─ Hai chiều liên tục (chat, cộng tác)    → WebSocket
   Nhiều instance → pub/sub theo người dùng; heartbeat < idle timeout;
   lưu sự kiện có id, gửi bù khi kết nối lại; trạng thái thật luôn từ API
```

## 7. Góc phỏng vấn

Câu hỏi về realtime thường xuất hiện trong bài chat, theo dõi giao hàng, bảng điều khiển trực tiếp. Phần được chấm điểm là kiến trúc nhiều server, không phải API của WebSocket.

:::interview "Thiết kế tính năng theo dõi đơn hàng thời gian thực cho 300.000 người dùng đồng thời."
**Cấu trúc câu trả lời:**

1. Chọn SSE vì dữ liệu một chiều, tự kết nối lại, có `Last-Event-ID`; giải thích vì sao không dùng polling (tải) và chưa cần WebSocket.
2. Realtime gateway riêng, I/O không chặn, nhiều instance; ước lượng bộ nhớ và file descriptor theo số kết nối.
3. Fan-out: service nghiệp vụ lưu sự kiện (có id) rồi publish lên kênh `user:<id>` của Redis pub/sub; gateway đang giữ kết nối đăng ký kênh đó.
4. Heartbeat ngắn hơn idle timeout của load balancer; khi kết nối lại, gửi bù sự kiện sau `Last-Event-ID`; trạng thái thật luôn lấy được qua API.
5. App ở nền: push notification.

**Điểm cộng:** nêu thundering herd khi một gateway chết và cách giảm (jitter, drain khi deploy); nhiều thiết bị của một người.

**Câu trả lời bị trừ điểm:** "dùng WebSocket là xong" mà không nói tới nhiều server và sự kiện bị lỡ.
:::

:::interview "SSE và WebSocket khác nhau thế nào? Khi nào chọn cái nào?"
**Trả lời:** SSE là một response HTTP kéo dài, server gửi các sự kiện văn bản xuống; một chiều; trình duyệt tự kết nối lại và gửi `Last-Event-ID`; chạy qua hạ tầng HTTP sẵn có nhưng cần tắt đệm. WebSocket nâng cấp kết nối HTTP thành kênh hai chiều (101 Switching Protocols), gửi frame theo cả hai hướng, ít overhead; phải tự làm kết nối lại, xác nhận, và cần proxy hỗ trợ upgrade. Chọn SSE khi server đẩy cập nhật; WebSocket khi client cũng gửi liên tục (chat, cộng tác).

**Câu trả lời bị trừ điểm:** "WebSocket luôn tốt hơn vì hai chiều".
:::

## Key takeaways

- Polling đơn giản nhưng tốn tải theo số người × tần suất; SSE cho server đẩy một chiều; WebSocket cho tương tác hai chiều.
- Kết nối giữ lâu là trạng thái: cần pub/sub theo người dùng (hoặc bảng định tuyến) để sự kiện tới đúng server.
- Heartbeat phải ngắn hơn idle timeout nhỏ nhất trên đường đi; tắt đệm ở proxy cho SSE.
- Kênh realtime có thể rớt bất cứ lúc nào: lưu sự kiện có id, gửi bù khi kết nối lại, trạng thái thật lấy qua API.
- Tách realtime gateway dùng I/O không chặn; client kết nối lại có jitter để tránh kết nối lại hàng loạt.
