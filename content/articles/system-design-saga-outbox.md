---
id: art-system-design-saga-outbox
slug: system-design-saga-outbox
title: "Saga và transactional outbox: giao dịch trải nhiều service mà không dùng 2PC"
summary: "Vì sao không có transaction chung giữa các service, 2PC hoạt động và vướng ở đâu, saga choreography và orchestration với bước bù trừ, thiếu isolation và cách chống, transactional outbox và CDC để gửi sự kiện không mất."
topic: system-design
subtopic: "Nâng cao"
level: advanced
readTimeMin: 31
tags: [saga, outbox, distributed-transaction, two-phase-commit, compensation, cdc, debezium, microservices]
updatedAt: 2026-11-13
relatedQuestions: [q-system-design-04, q-system-design-26]
relatedArticles: [system-design-idempotency, system-design-message-queues, system-design-consistency-cap, system-design-flash-sale, kafka-outbox-cdc, system-design-event-sourcing-cqrs, system-design-payment-ledger, system-design-distributed-transactions, system-design-saga-deep-dive, system-design-transactional-outbox]
---

Trong một ứng dụng với một database, đặt hàng là một transaction: trừ kho, tạo đơn, ghi thanh toán, cùng thành công hoặc cùng huỷ. Khi tồn kho, đơn hàng và thanh toán thuộc ba service với ba database, cái "cùng" đó biến mất. Thanh toán thành công nhưng đặt vận chuyển thất bại thì sao? Đơn đã lưu nhưng sự kiện gửi đi bị mất thì sao? Bài này giải thích vì sao giao dịch phân tán kiểu cổ điển hiếm khi được dùng, và hai pattern thay thế: saga cho chuỗi bước nghiệp vụ, outbox cho việc ghi dữ liệu và gửi sự kiện một cách nguyên tử.

## 1. Tổng quan: giao dịch trải nhiều service là gì và tại sao khó

Mục này trả lời: vấn đề xuất hiện khi nào, saga và outbox giải quyết phần nào của nó, và khi nào không nên tách để khỏi phải giải.

### 1.1 Vấn đề cần giải quyết

**ShopNow** tách thành các service, mỗi service sở hữu database riêng: order, inventory, payment, shipping. Luồng đặt hàng đi qua cả bốn. Các sự cố trong quý:

- Payment thu tiền thành công, shipping từ chối (địa chỉ ngoài vùng phục vụ). Đơn ở trạng thái "đã thanh toán" mãi, khách bị trừ tiền mà không nhận hàng, tồn kho bị giữ.
- Order service lưu đơn thành công rồi gửi sự kiện `OrderPlaced` tới Kafka; Kafka chập chờn đúng lúc đó, gửi thất bại. Đơn tồn tại nhưng inventory, shipping không bao giờ biết.
- Một bản sửa "gửi sự kiện trước, lưu đơn sau" làm ngược lại: sự kiện đi, lưu đơn lỗi, inventory giữ hàng cho một đơn không tồn tại.
- Hai khách đặt cùng lúc, thấy cùng "còn 1 chiếc"; một đơn đi tới bước thanh toán rồi bị huỷ, nhưng trong lúc đó khách kia đã nhận thông báo "hết hàng" vì chiếc cuối đang bị giữ.

### 1.2 Saga và outbox là gì

- **Saga** là một giao dịch nghiệp vụ dài được chia thành **chuỗi giao dịch cục bộ**, mỗi giao dịch nằm trong một service và một database. Mỗi bước có một **bước bù trừ** (*compensating transaction*) làm ngược tác dụng của nó về mặt nghiệp vụ. Khi một bước thất bại, saga chạy các bước bù trừ của những bước đã xong, theo thứ tự ngược.
- **Transactional outbox** giải quyết vấn đề "ghi database và gửi message phải cùng xảy ra": service ghi message vào một bảng `outbox` **trong cùng transaction** với dữ liệu nghiệp vụ; một tiến trình khác đọc bảng đó và gửi message tới broker.

Hình dung đặt một chuyến du lịch qua ba nhà cung cấp: vé máy bay, khách sạn, thuê xe. Không có cách nào khoá cả ba hệ thống rồi "commit" cùng lúc. Bạn đặt vé, rồi đặt khách sạn, rồi thuê xe. Nếu không còn xe, bạn huỷ khách sạn, rồi huỷ vé (có thể mất phí huỷ: bù trừ không phải lúc nào cũng hoàn hảo). Đó là saga. Outbox giống việc ghi vào sổ tay "cần gửi email xác nhận cho khách" ngay khi đặt vé xong, để dù điện thoại hết pin lúc đó, mở sổ ra vẫn biết còn việc phải làm.

```text
 Saga đặt hàng (điều phối):
   T1 tạo đơn PENDING  ->  T2 giữ kho  ->  T3 thu tiền  ->  T4 đặt vận chuyển  ->  T5 xác nhận đơn
   C1 huỷ đơn          <-  C2 nhả kho  <-  C3 hoàn tiền <-  (T4 thất bại)
```

### 1.3 Dùng để làm gì

- **Quy trình nghiệp vụ trải nhiều service**: đặt hàng, hoàn tiền, đăng ký người bán qua nhiều bước duyệt.
- **Giữ nhất quán cuối cùng** giữa các database mà không cần transaction phân tán.
- **Phát sự kiện không mất, không ma**: mọi thay đổi đã commit đều có sự kiện, không có sự kiện cho thay đổi đã rollback.
- **Đồng bộ dữ liệu sang hệ thống khác** (search, kho dữ liệu, cache) theo đúng thứ tự thay đổi.

### 1.4 Vì sao cần (và khi nào nên tránh phải dùng)

| Cách | Nhất quán | Khả dụng và độ trễ | Độ phức tạp |
|---|---|---|---|
| Một service, một database, một transaction | Mạnh, ACID đầy đủ | Tốt | Thấp nhất |
| 2PC (XA) giữa các database | Mạnh | Kém: khoá giữ suốt giao thức; coordinator chết làm treo | Cao, ít công nghệ hỗ trợ |
| Saga + outbox | Cuối cùng, không có isolation | Tốt: mỗi bước là transaction cục bộ ngắn | Cao: bù trừ, trạng thái trung gian, idempotency |

**Khi nào nên tránh:** nếu các dữ liệu luôn thay đổi cùng nhau và cần nhất quán mạnh (đơn hàng và dòng hàng, tồn kho và giữ chỗ của cùng một kho), **đừng** tách chúng ra hai service. Ranh giới service sai là nguyên nhân phổ biến nhất của những saga không nên tồn tại. Một modular monolith với một database giải quyết nhiều bài toán "giao dịch phân tán" bằng một transaction bình thường.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Idempotency](system-design-idempotency) (consumer chịu trùng lặp), [Message queue](system-design-message-queues) (at-least-once, thứ tự theo khoá).

- **Mục 2**: thuật ngữ.
- **Mục 3**: 2PC hoạt động và vướng ở đâu; saga và các loại bước; choreography và orchestration; saga không có isolation và cách chống; outbox và CDC; lưu trạng thái saga và khi bù trừ thất bại.
- **Mục 4**: orchestrator cho saga đặt hàng của ShopNow, bảng outbox và relay, outbox bằng Debezium, thiết kế bù trừ cho thanh toán và tồn kho, test saga thất bại giữa chừng.
- **Mục 5–7**: các bẫy; so sánh; vận hành.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn thiết kế được một saga có bù trừ đúng, chọn được choreography hay orchestration, và cài được outbox để không mất sự kiện.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Local transaction** | Transaction trong một database của một service | Inventory trừ kho |
| **2PC** | Giao thức hai pha: chuẩn bị rồi commit, do một coordinator điều khiển | XA transaction |
| **Saga** | Chuỗi transaction cục bộ, có bù trừ khi thất bại | Saga đặt hàng |
| **Compensating transaction** | Bước làm ngược tác dụng nghiệp vụ của một bước đã commit | Hoàn tiền cho bước thu tiền |
| **Pivot transaction** | Bước quyết định: qua được bước này thì saga phải đi tới cuối | Thu tiền thành công |
| **Choreography** | Các service phản ứng với sự kiện của nhau, không có điều phối trung tâm | Inventory nghe `OrderCreated` |
| **Orchestration** | Một orchestrator ra lệnh từng bước và xử lý kết quả | `OrderSaga` gửi lệnh `ReserveStock` |
| **Semantic lock** | Trạng thái nghiệp vụ đánh dấu dữ liệu đang trong saga | Đơn ở `PENDING`, hàng ở `RESERVED` |
| **Dual write** | Ghi vào hai hệ thống (database và broker) mà không có transaction chung | Lưu đơn rồi gửi Kafka |
| **Outbox** | Bảng chứa message cần gửi, ghi cùng transaction với dữ liệu | Bảng `outbox_events` |
| **CDC** | Đọc thay đổi từ nhật ký của database để phát ra ngoài | Debezium đọc WAL của PostgreSQL |

**Mô hình tư duy:** saga đổi **atomicity tức thời** lấy **atomicity cuối cùng về mặt nghiệp vụ**: tại mọi thời điểm hệ thống có thể ở trạng thái trung gian, nhưng mọi đường đi đều dẫn tới hoặc "hoàn tất" hoặc "đã bù trừ". Outbox đảm bảo bước "báo cho người khác biết" không bao giờ bị tách rời khỏi bước "thay đổi dữ liệu".

## 3. Cơ chế hoạt động

Mục này đi qua 2PC và lý do nó ít được dùng, cấu trúc của saga, hai cách điều phối, vấn đề thiếu isolation, outbox và CDC, và cách saga tồn tại qua sự cố.

### 3.1 2PC hoạt động và vướng ở đâu

**Two-phase commit** có một **coordinator** và nhiều **participant** (các database):

1. **Pha chuẩn bị**: coordinator gửi "prepare" cho mọi participant. Mỗi participant thực hiện thay đổi, ghi xuống nhật ký bền, **giữ khoá** trên dữ liệu liên quan, rồi trả lời "sẵn sàng" hoặc "không".
2. **Pha commit**: nếu mọi participant đều sẵn sàng, coordinator ghi quyết định "commit" vào nhật ký của nó, rồi gửi "commit" cho tất cả; nếu một participant nói "không", gửi "rollback".
3. Participant nhận quyết định, commit hoặc rollback, **nhả khoá**.

Vướng ở đâu:

- **Chặn khi coordinator chết**: participant đã "sẵn sàng" không được tự quyết commit hay rollback (có thể participant khác đã commit); nó giữ khoá **cho tới khi** coordinator hồi phục. Dữ liệu bị khoá trong thời gian đó, các transaction khác phải chờ.
- **Khoá giữ suốt giao thức**: ít nhất hai vòng mạng tới mọi participant, cộng thời gian chờ participant chậm nhất. Thông lượng giảm, độ trễ tăng.
- **Availability nhân lại**: mọi participant phải sống để commit (bài [System design nhập môn](system-design-fundamentals), availability nối tiếp).
- **Ít công nghệ hỗ trợ**: PostgreSQL có `PREPARE TRANSACTION` (mặc định tắt, `max_prepared_transactions = 0`); HTTP API, hầu hết broker và dịch vụ bên ngoài (cổng thanh toán) không tham gia được 2PC.

Hệ quả thực tế: 2PC còn được dùng **bên trong** một hệ thống phân tán được thiết kế cho nó (các database phân tán dùng biến thể của nó giữa các shard), nhưng gần như không dùng **giữa** các microservice.

### 3.2 Cấu trúc của một saga

Saga đặt hàng của ShopNow có năm bước. Mỗi bước thuộc một trong ba loại, và loại quyết định cách xử lý lỗi:

| Bước | Service | Loại | Bù trừ |
|---|---|---|---|
| T1 tạo đơn `PENDING` | order | Bù trừ được | C1: đánh dấu đơn `CANCELLED` |
| T2 giữ chỗ tồn kho | inventory | Bù trừ được | C2: nhả chỗ giữ |
| T3 thu tiền | payment | **Pivot** | C3: hoàn tiền (chỉ khi lỗi trước pivot thì không cần) |
| T4 đặt vận chuyển | shipping | **Thử lại được** | Không có: phải thành công, thử lại tới khi được |
| T5 xác nhận đơn `CONFIRMED` | order | Thử lại được | Không có |

1. **Bước bù trừ được** (trước pivot): có thể thất bại; nếu thất bại, chạy bù trừ của các bước trước.
2. **Pivot**: bước "không quay đầu". Nếu nó thành công, saga **phải** đi tới cuối.
3. **Bước thử lại được** (sau pivot): không được phép thất bại vĩnh viễn; chỉ thử lại cho tới khi thành công.

Sắp xếp bước theo cấu trúc này làm saga dễ đúng: đặt các bước **dễ thất bại** và **rẻ để bù trừ** lên trước pivot. Với ShopNow, sự cố đầu tiên ở mục 1.1 (shipping từ chối địa chỉ sau khi đã thu tiền) xảy ra vì kiểm tra vùng phục vụ nằm **sau** pivot; sửa đúng là đưa bước "kiểm tra và giữ chỗ vận chuyển" lên trước bước thu tiền, để bước sau pivot chỉ còn là "xác nhận chỗ đã giữ", một bước gần như không thể thất bại vì lý do nghiệp vụ.

Bù trừ là **ngược về nghiệp vụ**, không phải xoá dấu vết: hoàn tiền là một giao dịch mới có mã riêng, không phải xoá giao dịch thu tiền; huỷ đơn là đổi trạng thái, không phải xoá dòng. Khách vẫn có thể thấy "đã trừ tiền rồi hoàn lại", và một số bước không bù trừ hoàn hảo được (email "đặt hàng thành công" đã gửi chỉ bù trừ được bằng email "rất tiếc, đơn bị huỷ").

### 3.3 Choreography và orchestration

Hai cách để các bước của saga nối với nhau:

**Choreography** (biên đạo): không có ai điều phối. Mỗi service nghe sự kiện, làm phần của mình, phát sự kiện tiếp theo. Order phát `OrderCreated`; inventory nghe, giữ kho, phát `StockReserved`; payment nghe `StockReserved`, thu tiền, phát `PaymentCompleted`... Khi lỗi, service phát sự kiện lỗi (`PaymentFailed`), các service trước nghe và tự bù trừ.

**Orchestration** (điều phối): một **orchestrator** (thường nằm trong order service) giữ trạng thái của saga, gửi **lệnh** cho từng service và nhận **kết quả**. Sơ đồ dưới đây là luồng lỗi ở bước vận chuyển với orchestrator:

```flow
title: Saga điều phối: vận chuyển từ chối, orchestrator chạy bù trừ theo thứ tự ngược
actors: OrderSaga, Inventory, Payment, Shipping
OrderSaga -> OrderSaga: T1: tạo đơn PENDING, lưu trạng thái saga | Mỗi bước được ghi lại để tiếp tục sau sự cố.
OrderSaga -> Inventory: lệnh ReserveStock(order 5001)
Inventory --> OrderSaga: StockReserved
OrderSaga -> Payment: lệnh Charge(order 5001, 1.250.000)
Payment --> OrderSaga: PaymentCompleted | Pivot đã qua (trong thiết kế cũ, chưa sửa thứ tự bước).
OrderSaga -> Shipping: lệnh BookShipment(order 5001)
Shipping --> OrderSaga: ShipmentRejected: ngoài vùng phục vụ
OrderSaga -> Payment: bù trừ: Refund(order 5001) | Chạy ngược: bước sau cùng đã xong được bù trừ trước.
Payment --> OrderSaga: Refunded
OrderSaga -> Inventory: bù trừ: ReleaseStock(order 5001)
Inventory --> OrderSaga: StockReleased
OrderSaga -> OrderSaga: đơn CANCELLED, saga kết thúc ở trạng thái đã bù trừ
```

| Tiêu chí | Choreography | Orchestration |
|---|---|---|
| Phụ thuộc | Mỗi service biết sự kiện của service khác | Các service chỉ biết lệnh của mình; orchestrator biết cả luồng |
| Nhìn thấy cả luồng | Phải ghép từ nhiều service, khó | Một chỗ (code và bảng trạng thái của orchestrator) |
| Thêm bước | Thêm một service nghe sự kiện; dễ nhưng dễ tạo vòng phụ thuộc | Sửa orchestrator |
| Xử lý lỗi, bù trừ | Rải ở mọi service | Tập trung |
| Điểm tập trung | Không | Orchestrator (không phải điểm hỏng nếu trạng thái lưu bền) |
| Hợp với | 2–3 bước, ít nhánh | Nhiều bước, nhiều nhánh lỗi, cần theo dõi |

Hệ quả thực tế: với luồng nghiệp vụ quan trọng có nhiều bước và nhiều nhánh lỗi (đặt hàng, hoàn tiền), orchestration dễ hiểu, dễ theo dõi và dễ sửa hơn. Choreography hợp với các phản ứng phụ, độc lập (gửi email, cộng điểm khi đơn hoàn tất), nơi không có bù trừ phức tạp.

### 3.4 Saga không có isolation và cách chống

Saga có A (cuối cùng mọi bước hoặc hoàn tất hoặc bù trừ), C (mỗi bước giữ ràng buộc của service mình), D (mỗi bước commit bền), nhưng **không có I**: các bước commit riêng lẻ, nên saga khác (và người dùng khác) **thấy** trạng thái trung gian. Các hiện tượng tương tự anomaly của database (bài [Isolation level](database-isolation-levels)):

- **Lost update**: saga A đọc dữ liệu, saga B sửa nó, saga A ghi đè hoặc bù trừ dựa trên giá trị cũ.
- **Dirty read**: saga B đọc dữ liệu mà saga A đã ghi nhưng sau đó bù trừ (sự cố cuối ở mục 1.1: khách thấy "hết hàng" vì chiếc cuối đang bị một saga sắp huỷ giữ).

Các biện pháp chống (theo cách phân loại phổ biến của Chris Richardson):

1. **Semantic lock**: bước đầu đánh dấu dữ liệu bằng trạng thái trung gian (`PENDING`, `RESERVED`); các thao tác khác biết dữ liệu đang "dở" và xử lý tương ứng (từ chối, chờ, hoặc hiển thị "đang giữ chỗ"). Bước cuối hoặc bù trừ xoá dấu đó.
2. **Commutative update**: thiết kế thao tác cho thứ tự áp dụng không quan trọng (trừ và cộng số lượng thay vì gán giá trị), để bù trừ không ghi đè thay đổi của saga khác.
3. **Đọc lại giá trị** (*reread value*): trước khi cập nhật, kiểm tra dữ liệu chưa đổi kể từ khi đọc (optimistic locking).
4. **Sắp xếp bước** (*pessimistic view*): đặt bước làm tăng rủi ro dirty read về sau, ví dụ giảm tồn kho **hiển thị** chỉ ở bước cuối.

Hệ quả thực tế: thiết kế saga phải trả lời "trong lúc saga đang chạy, người khác nhìn thấy gì": hàng đang giữ có tính là hết không, đơn `PENDING` hiển thị thế nào cho khách. Câu trả lời là quyết định nghiệp vụ, không phải chi tiết kỹ thuật.

### 3.5 Outbox: ghi dữ liệu và gửi message cùng nhau

Sự cố thứ hai và thứ ba ở mục 1.1 là **dual write**: hai hệ thống (database và broker), không có transaction chung, nên mọi thứ tự ghi đều có cửa sổ để một bên thành công, bên kia thất bại. Outbox đưa việc "gửi" vào cùng database:

```flow
title: Transactional outbox: dữ liệu và message ghi cùng transaction, relay gửi sau
actors: OrderService, PostgreSQL, Outbox relay, Kafka
OrderService -> PostgreSQL: BEGIN; INSERT orders (5001, PENDING)
OrderService -> PostgreSQL: INSERT outbox_events (OrderCreated 5001); COMMIT | Cùng transaction: hoặc có cả hai, hoặc không có gì.
PostgreSQL --> OrderService: commit thành công | OrderService không gọi Kafka trực tiếp.
Outbox relay -> PostgreSQL: SELECT sự kiện chưa gửi ORDER BY id | Polling hoặc đọc WAL bằng CDC.
PostgreSQL --> Outbox relay: OrderCreated 5001
Outbox relay -> Kafka: send(key = 5001)
Kafka --> Outbox relay: ack (acks=all)
Outbox relay -> PostgreSQL: đánh dấu đã gửi | Relay chết giữa send và đánh dấu: sự kiện được gửi lại (at-least-once).
note: Kafka lỗi thì sự kiện nằm chờ trong bảng, được gửi khi Kafka hồi phục; không bao giờ mất
```

Các tính chất:

1. **Không mất**: sự kiện đã commit cùng dữ liệu; relay sẽ gửi nó khi broker sẵn sàng.
2. **Không ma**: transaction rollback thì không có sự kiện.
3. **Có thể trùng**: relay gửi xong nhưng chết trước khi đánh dấu, lần chạy sau gửi lại. Consumer phải idempotent (bài [Idempotency](system-design-idempotency)); mỗi sự kiện mang id duy nhất từ bảng outbox để consumer khử trùng.
4. **Thứ tự**: relay đọc theo thứ tự id (hoặc thứ tự WAL), gửi với khoá là id của thực thể, nên các sự kiện của một đơn giữ thứ tự (bài [Message queue](system-design-message-queues)).

Hai cách cài relay:

| Cách | Cơ chế | Ưu | Nhược |
|---|---|---|---|
| **Polling** | Định kỳ truy vấn bảng outbox, gửi, đánh dấu | Đơn giản, không thêm hạ tầng | Độ trễ bằng chu kỳ quét; truy vấn liên tục vào database |
| **CDC** (Debezium) | Đọc thay đổi từ WAL qua logical decoding, phát mỗi dòng outbox mới thành message | Độ trễ thấp, không truy vấn bảng | Thêm hạ tầng (Kafka Connect), cần replication slot, dọn bảng outbox riêng |

### 3.6 Saga sống qua sự cố

Orchestrator có thể chết giữa saga. Để saga tiếp tục được:

1. **Trạng thái saga lưu bền**: bảng `order_sagas` ghi bước hiện tại, trạng thái (`RUNNING`, `COMPENSATING`, `COMPLETED`, `COMPENSATED`), dữ liệu cần cho các bước sau. Mỗi lần chuyển bước là một transaction cục bộ cập nhật bảng này **và** ghi lệnh tiếp theo vào outbox.
2. **Lệnh và phản hồi qua message**: orchestrator không gọi đồng bộ rồi chờ; nó ghi lệnh vào outbox, phản hồi đến sau như một message. Orchestrator khởi động lại chỉ cần đọc bảng trạng thái và tiếp tục nhận phản hồi.
3. **Mọi bước và mọi bù trừ idempotent**: lệnh có thể được giao hai lần (relay gửi lại, orchestrator thử lại); `ReserveStock(order 5001)` lần hai phải trả kết quả cũ, không giữ thêm.
4. **Timeout cho mỗi bước**: không nhận phản hồi sau một thời gian thì gửi lại lệnh (an toàn nhờ idempotency), hoặc sau nhiều lần thì chuyển sang bù trừ.
5. **Bù trừ phải thành công cuối cùng**: bù trừ thất bại (cổng thanh toán lỗi khi hoàn tiền) thì **thử lại** với backoff, không bỏ cuộc; sau một ngưỡng, đưa saga vào trạng thái "cần xử lý tay" và cảnh báo. Không có bước "bù trừ cho bù trừ".

## 4. Sử dụng trong thực tế

Phần này cài saga đặt hàng của ShopNow theo kiểu điều phối, với bảng outbox, relay, phiên bản CDC bằng Debezium, thiết kế bù trừ cụ thể, và test cho nhánh lỗi.

### 4.1 Trạng thái saga và orchestrator

Sau khi sửa thứ tự bước (mục 3.2), saga có thứ tự: tạo đơn, giữ kho, giữ chỗ vận chuyển, thu tiền (pivot), xác nhận vận chuyển, xác nhận đơn.

```sql
CREATE TABLE order_sagas (
    order_id     text        PRIMARY KEY,
    step         text        NOT NULL,          -- RESERVE_STOCK, HOLD_SHIPMENT, CHARGE, CONFIRM_SHIPMENT, DONE
    status       text        NOT NULL,          -- RUNNING, COMPENSATING, COMPLETED, COMPENSATED, NEEDS_ATTENTION
    payload      jsonb       NOT NULL,          -- dữ liệu cho các bước: khách, địa chỉ, số tiền, mã giữ chỗ
    attempts     int         NOT NULL DEFAULT 0,
    deadline_at  timestamptz NOT NULL,          -- quá hạn thì gửi lại lệnh hoặc bù trừ
    version      int         NOT NULL DEFAULT 0
);
```

```java
@Service
public class OrderSaga {
    private final SagaRepository sagas;
    private final Outbox outbox;                       // ghi vào bảng outbox_events trong transaction hiện tại

    @Transactional
    public void start(PlaceOrder cmd) {
        orders.createPending(cmd);
        sagas.insert(SagaState.start(cmd));                                      // step = RESERVE_STOCK
        outbox.add("inventory-commands", cmd.orderId(), new ReserveStock(cmd.orderId(), cmd.items()));
    }

    @Transactional
    public void on(SagaReply reply) {                                            // mọi phản hồi đi qua đây
        SagaState s = sagas.lockForUpdate(reply.orderId());                       // SELECT ... FOR UPDATE: xử lý tuần tự theo đơn
        if (!s.expects(reply)) return;                                            // phản hồi trùng hoặc lỗi thời: bỏ qua

        switch (reply) {
            case StockReserved r     -> advance(s, Step.HOLD_SHIPMENT, "shipping-commands", new HoldShipment(s.orderId(), s.address()));
            case ShipmentHeld r      -> advance(s, Step.CHARGE, "payment-commands", new Charge(s.orderId(), s.amount(), s.idemKey()));
            case PaymentCompleted r  -> advance(s, Step.CONFIRM_SHIPMENT, "shipping-commands", new ConfirmShipment(s.orderId(), r.paymentId()));
            case ShipmentConfirmed r -> { orders.confirm(s.orderId()); sagas.save(s.completed()); }
            case StepFailed f when s.step().beforePivot() -> compensate(s, f.reason());
            case StepFailed f        -> retryLater(s);                                // sau pivot: chỉ thử lại
            default -> { }
        }
    }

    private void compensate(SagaState s, String reason) {
        sagas.save(s.compensating(reason));
        for (Step done : s.completedSteps().reversed()) {                         // ngược thứ tự
            outbox.add(done.service() + "-commands", s.orderId(), done.compensation(s));
        }
        orders.cancel(s.orderId(), reason);
    }
}
```

Các điểm quyết định:

1. **Mỗi phản hồi xử lý trong một transaction**: đọc trạng thái (có khoá dòng), cập nhật trạng thái, ghi lệnh tiếp theo vào outbox; cả ba cùng commit. Orchestrator chết ở bất kỳ đâu cũng không mất bước nào.
2. **`expects(reply)`** loại phản hồi trùng (message giao lại) hoặc phản hồi cho bước đã qua.
3. **Lỗi trước pivot thì bù trừ, sau pivot thì thử lại**: đúng cấu trúc ở mục 3.2.
4. **Bù trừ gửi song song qua outbox** cho các service đã thực hiện bước; mỗi bù trừ idempotent. Trạng thái cuối `COMPENSATED` được ghi khi nhận đủ phản hồi của các bù trừ.
5. **Không dùng thư viện saga nào** cho ví dụ; với nhiều saga, các framework (Temporal, Camunda, Axon) cung cấp sẵn lưu trạng thái, timeout, thử lại; cần cân nhắc chi phí học và vận hành.

### 4.2 Bảng outbox và relay bằng polling

```sql
CREATE TABLE outbox_events (
    id            bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    aggregatetype text        NOT NULL,              -- đích: inventory-commands, order-events...
    aggregateid   text        NOT NULL,              -- khoá message: mã đơn
    type          text        NOT NULL,              -- ReserveStock, OrderCreated...
    payload       jsonb       NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    sent_at       timestamptz
);
CREATE INDEX outbox_unsent_idx ON outbox_events (id) WHERE sent_at IS NULL;   -- partial index: chỉ dòng chưa gửi
```

```java
@Component
class OutboxRelay {
    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;

    @Scheduled(fixedDelay = 200)
    @SchedulerLock(name = "outbox-relay", lockAtMostFor = "PT1M")     // một relay tại một thời điểm: giữ thứ tự
    @Transactional
    public void relay() {
        List<OutboxRow> rows = jdbc.sql("""
                SELECT id, aggregatetype, aggregateid, type, payload FROM outbox_events
                WHERE sent_at IS NULL ORDER BY id LIMIT 200
                """).query(OutboxRow.class).list();
        for (OutboxRow r : rows) {
            ProducerRecord<String, String> rec = new ProducerRecord<>(r.aggregatetype(), r.aggregateid(), r.payload());
            rec.headers().add("eventId", Long.toString(r.id()).getBytes(UTF_8));     // để consumer khử trùng
            rec.headers().add("eventType", r.type().getBytes(UTF_8));
            kafka.send(rec).join();                                                    // chờ ack trước khi đánh dấu
        }
        if (!rows.isEmpty()) {
            jdbc.sql("UPDATE outbox_events SET sent_at = now() WHERE id IN (:ids)")
                .param("ids", rows.stream().map(OutboxRow::id).toList()).update();
        }
    }
}
```

Các điểm quyết định:

1. **Một relay tại một thời điểm** (ShedLock): nhiều relay song song có thể gửi các sự kiện của cùng một đơn theo thứ tự đảo. Muốn song song, chia theo khoá (mỗi relay một phần `aggregateid`).
2. **Chờ ack rồi mới đánh dấu**: Kafka lỗi thì `join()` ném exception, transaction rollback, không đánh dấu gì, lần chạy sau gửi lại.
3. **Dọn bảng**: job xoá dòng đã gửi quá 7 ngày theo lô (hoặc partition theo ngày), giữ bảng nhỏ để truy vấn quét nhanh.
4. **Độ trễ**: tối đa khoảng chu kỳ quét (200 ms) cộng thời gian gửi. Với tải lớn, polling liên tục tạo truy vấn đều đặn vào database; đó là lúc cân nhắc CDC.

### 4.3 Outbox bằng CDC với Debezium

Debezium chạy trong Kafka Connect, đọc WAL của PostgreSQL qua logical decoding, và có sẵn bộ chuyển đổi "outbox event router" biến mỗi dòng mới trong bảng outbox thành một message:

```json
{
  "name": "order-outbox",
  "config": {
    "connector.class": "io.debezium.connector.postgresql.PostgresConnector",
    "database.hostname": "order-db",
    "database.dbname": "orders",
    "database.user": "debezium",
    "plugin.name": "pgoutput",
    "slot.name": "order_outbox",
    "table.include.list": "public.outbox_events",
    "topic.prefix": "orderdb",
    "transforms": "outbox",
    "transforms.outbox.type": "io.debezium.transforms.outbox.EventRouter",
    "transforms.outbox.route.topic.replacement": "${routedByValue}"
  }
}
```

Bộ định tuyến mặc định đọc các cột `id`, `aggregatetype`, `aggregateid`, `type`, `payload` (đó là lý do bảng ở mục 4.2 dùng đúng các tên này): `aggregatetype` chọn topic, `aggregateid` làm khoá message, `id` đi vào header để consumer khử trùng. Các điểm vận hành:

1. **Replication slot** giữ WAL cho tới khi Debezium đọc; Debezium ngừng lâu thì WAL tích tụ và có thể làm đầy đĩa primary (bài [Replication](database-replication), mục replication slot). Đặt `max_slot_wal_keep_size` và cảnh báo khi slot trễ.
2. **Bảng outbox vẫn phải dọn**: CDC không xoá dòng; ứng dụng có thể chèn rồi xoá ngay trong cùng transaction (Debezium vẫn thấy lệnh chèn trong WAL) để bảng không lớn lên.
3. **Không còn cột `sent_at`**: vị trí đã đọc được Debezium lưu trong offset của Kafka Connect.

### 4.4 Thiết kế bù trừ cho thanh toán và tồn kho

Bù trừ phải idempotent, bền với việc bị giao trước bước gốc, và để lại dấu vết nghiệp vụ.

```java
@Component
class InventoryCommandHandler {
    @KafkaListener(topics = "inventory-commands", groupId = "inventory-service")
    @Transactional
    void on(InventoryCommand cmd) {
        switch (cmd) {
            case ReserveStock r -> {
                if (reservations.exists(r.orderId())) { replyAgain(r.orderId()); return; }        // trùng lệnh
                if (reservations.isReleased(r.orderId())) { reply(r.orderId(), new StepFailed("đã huỷ")); return; }
                boolean ok = stock.tryReserve(r.items());                                          // UPDATE ... WHERE available >= qty
                reservations.save(r.orderId(), ok ? Status.RESERVED : Status.FAILED);
                reply(r.orderId(), ok ? new StockReserved() : new StepFailed("hết hàng"));
            }
            case ReleaseStock r -> {
                Reservation res = reservations.find(r.orderId());
                if (res == null) {                                                                 // bù trừ tới trước lệnh gốc
                    reservations.save(r.orderId(), Status.RELEASED);                               // ghi "đã huỷ" để chặn lệnh gốc tới sau
                } else if (res.status() == Status.RESERVED) {
                    stock.release(res.items());
                    reservations.save(r.orderId(), Status.RELEASED);
                }                                                                                  // đã RELEASED: không làm gì
                reply(r.orderId(), new StockReleased());
            }
        }
    }
}
```

Các điểm quyết định:

1. **Bù trừ có thể tới trước lệnh gốc** (lệnh gốc bị trễ trong hàng đợi, orchestrator đã timeout và bù trừ): ghi nhận "đã huỷ" để khi lệnh gốc tới sau thì từ chối nó. Đây là trường hợp dễ quên nhất.
2. **Giữ chỗ là semantic lock**: hàng ở trạng thái `RESERVED` không hiển thị là "có thể bán" nhưng cũng không hiển thị "hết hàng"; trang sản phẩm có thể hiện "đang có người đặt" (mục 3.4).
3. **Hoàn tiền** là giao dịch mới tới cổng thanh toán, với khoá idempotency dẫn xuất từ mã đơn (`refund:5001`), nên gửi lại lệnh hoàn tiền không hoàn hai lần. Hoàn tiền có thể mất vài ngày mới về tài khoản khách; saga coi bước bù trừ xong khi cổng xác nhận đã nhận yêu cầu, còn trạng thái tiền về là việc của đối soát.

### 4.5 Test nhánh lỗi của saga

Nhánh thành công dễ test; giá trị của saga nằm ở các nhánh lỗi. Một test tích hợp với Kafka và PostgreSQL thật (Testcontainers), các service phía sau được giả lập bằng consumer trong test:

```java
@Test
void paymentFailureReleasesStockAndShipmentHoldAndCancelsOrder() {
    fakeInventory.willReply(StockReserved::new);
    fakeShipping.willReplyToHold(ShipmentHeld::new);
    fakePayment.willReply(() -> new StepFailed("thẻ bị từ chối"));

    saga.start(placeOrder("ORD-5001"));

    await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
        assertThat(sagas.find("ORD-5001").status()).isEqualTo(SagaStatus.COMPENSATED);
        assertThat(orders.find("ORD-5001").status()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(fakeInventory.received()).containsSubsequence(ReserveStock.class, ReleaseStock.class);
        assertThat(fakeShipping.received()).containsSubsequence(HoldShipment.class, ReleaseShipmentHold.class);
        assertThat(fakePayment.received()).doesNotHaveAnyElementsOfTypes(Refund.class);   // chưa thu thì không hoàn
    });
}
```

Bộ test tối thiểu cho một saga:

1. Lỗi ở **từng** bước trước pivot: đúng các bù trừ được gửi, theo thứ tự ngược.
2. Lỗi sau pivot: **không** bù trừ, bước được thử lại tới khi thành công.
3. **Phản hồi trùng** cho mỗi bước: trạng thái không đổi, không có lệnh trùng.
4. **Orchestrator khởi động lại** giữa saga (dừng ứng dụng sau bước 2, khởi động lại): saga tiếp tục và kết thúc đúng.
5. **Bù trừ tới trước lệnh gốc** ở inventory (mục 4.4): lệnh gốc tới sau bị từ chối.

### 4.6 Choreography cho các phản ứng phụ

Không phải mọi việc sau khi đặt hàng đều thuộc saga. Cộng điểm thưởng, gửi email, cập nhật thống kê không ảnh hưởng tới việc đơn thành công hay bị huỷ, và không cần bù trừ phức tạp. Chúng nghe **sự kiện kết quả** do order service phát qua outbox, không nghe lệnh của orchestrator:

```java
@Component
class LoyaltyReactions {
    @KafkaListener(topics = "order-events", groupId = "loyalty-service")
    @Transactional
    void on(OrderEvent e) {
        switch (e) {
            case OrderConfirmed c -> ledger.earnOnce(c.orderId(), c.customerId(), c.totalVnd() / 10_000);   // unique theo mã đơn
            case OrderRefunded r  -> ledger.revokeOnce(r.orderId());                                        // đơn hoàn tiền: thu hồi điểm
            default -> { }
        }
    }
}
```

Các điểm quyết định:

1. **Nghe `OrderConfirmed`, không nghe `OrderCreated`**: chỉ phản ứng khi saga đã đi tới kết quả cuối, nên không phải bù trừ cho đơn bị huỷ giữa chừng.
2. **Thu hồi là một phản ứng bình thường** với sự kiện `OrderRefunded`, không phải bước bù trừ của saga; orchestrator không cần biết loyalty service tồn tại.
3. **Idempotent theo mã đơn** (`earnOnce`, `revokeOnce`): sự kiện giao lại không cộng hoặc trừ hai lần (bài [Idempotency](system-design-idempotency), mục consumer).
4. **Thêm phản ứng mới** (gửi khảo sát sau khi giao hàng) là thêm một consumer group mới, không sửa order service hay orchestrator.

Ranh giới thực tế giữa hai kiểu: bước nào mà thất bại của nó phải làm **huỷ đơn** thì thuộc saga điều phối; bước nào chỉ cần **cuối cùng xảy ra** thì là phản ứng theo kiểu choreography. Kiểm chứng bằng test: phát `OrderConfirmed` hai lần cho cùng đơn, số dư điểm chỉ tăng một lần; phát tiếp `OrderRefunded`, số dư trở về như trước.

## 5. Bẫy thường gặp và sự cố

### 5.1 Dual write

- **Triệu chứng:** dữ liệu và sự kiện lệch nhau: đơn tồn tại không có sự kiện, hoặc sự kiện cho đơn không tồn tại.
- **Nguyên nhân:** ghi database và gửi broker là hai thao tác không có transaction chung (mục 3.5).
- **Cách phát hiện:** đối soát số đơn mỗi giờ với số sự kiện `OrderCreated`.
- **Cách sửa:** outbox (polling hoặc CDC).

### 5.2 Bước dễ thất bại nằm sau pivot

- **Triệu chứng:** phải hoàn tiền thường xuyên vì bước sau thu tiền bị từ chối.
- **Nguyên nhân:** thứ tự bước không theo cấu trúc bù trừ được, pivot, thử lại được.
- **Cách sửa:** đưa kiểm tra và giữ chỗ lên trước pivot; bước sau pivot chỉ xác nhận những gì đã giữ.

### 5.3 Bù trừ không idempotent hoặc không chịu được thứ tự đảo

- **Triệu chứng:** tồn kho tăng sai sau sự cố (nhả kho hai lần); hàng bị giữ cho đơn đã huỷ.
- **Nguyên nhân:** bù trừ cộng lại số lượng mỗi lần nhận lệnh; không xử lý lệnh gốc tới sau bù trừ.
- **Cách sửa:** trạng thái theo từng đơn (`RESERVED`, `RELEASED`), lệnh lặp không làm gì, ghi nhận "đã huỷ" khi bù trừ tới trước (mục 4.4).

### 5.4 Saga không được ai theo dõi

- **Triệu chứng:** hàng trăm saga kẹt ở `RUNNING` nhiều ngày; khách hỏi trạng thái đơn mà không ai trả lời được.
- **Nguyên nhân:** không có timeout, không có cảnh báo, không có công cụ xem trạng thái.
- **Cách sửa:** `deadline_at` cho từng bước, job quét saga quá hạn, cảnh báo, màn hình quản trị (mục 7).

:::pitfall Gửi sự kiện trong @Transactional trước khi commit
`kafkaTemplate.send(...)` gọi bên trong method `@Transactional` gửi sự kiện **trước** khi database commit. Transaction rollback sau đó thì sự kiện đã đi rồi. Dùng outbox; tối thiểu là gửi sau commit (`@TransactionalEventListener(AFTER_COMMIT)`) và chấp nhận có thể mất khi ứng dụng chết đúng lúc đó.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Nhu cầu | Lựa chọn | Lý do |
|---|---|---|
| Dữ liệu luôn đổi cùng nhau, cần nhất quán mạnh | **Một service, một transaction** | Tránh hẳn bài toán; xem lại ranh giới service |
| Quy trình nhiều service, ít bước, ít nhánh lỗi | Saga choreography | Đơn giản, không có điểm điều phối |
| Quy trình quan trọng, nhiều bước và nhánh lỗi | Saga orchestration | Một chỗ để hiểu, theo dõi, sửa |
| Quy trình rất dài, nhiều chờ đợi (duyệt tay, hẹn giờ) | Workflow engine (Temporal, Camunda) | Lưu trạng thái, timeout, thử lại có sẵn |
| Phát sự kiện khi dữ liệu đổi, tải vừa | Outbox + polling | Không thêm hạ tầng |
| Phát sự kiện tải lớn, độ trễ thấp | Outbox + CDC (Debezium) | Không truy vấn bảng liên tục |
| Các database cùng hỗ trợ và chấp nhận chặn | 2PC | Hiếm khi đáng trong microservice |

## 7. Vận hành production

- **Bảng điều khiển saga**: số saga theo trạng thái, thời gian trung bình mỗi bước, saga quá hạn; màn hình tra một đơn để thấy saga đang ở bước nào và lịch sử lệnh, phản hồi.
- **Cảnh báo**: saga ở `RUNNING` quá thời hạn; saga vào `NEEDS_ATTENTION`; tỉ lệ bù trừ tăng đột biến (thường là dấu hiệu một service phía sau lỗi).
- **Outbox**: số dòng chưa gửi và tuổi của dòng cũ nhất (relay kẹt hoặc broker lỗi); với CDC, độ trễ của replication slot.
- **Đối soát hằng ngày**: đơn `CONFIRMED` phải có thanh toán và vận chuyển; đơn `CANCELLED` sau khi thu tiền phải có hoàn tiền; tồn kho giữ chỗ phải khớp với đơn đang mở.
- **Quy trình xử lý tay**: saga `NEEDS_ATTENTION` cần người quyết định (hoàn tiền tay, liên hệ khách); ghi rõ ai sở hữu việc này và công cụ để gửi lại lệnh hay đánh dấu đã xử lý.
- **Thay đổi saga đang chạy**: deploy phiên bản mới của orchestrator trong khi còn saga cũ đang chạy; trạng thái lưu phải đọc được bởi code mới (phiên bản định dạng trong `payload`), và bước mới không được làm hỏng saga cũ.

## 8. Góc phỏng vấn

:::interview "Saga pattern: choreography và orchestration khác nhau thế nào? Xử lý compensation ra sao?"
Saga là chuỗi transaction cục bộ với bước bù trừ; lỗi thì bù trừ các bước đã xong theo thứ tự ngược. Choreography: các service phản ứng sự kiện của nhau, đơn giản nhưng luồng khó thấy; orchestration: một orchestrator giữ trạng thái, ra lệnh, xử lý bù trừ tập trung. Bù trừ là ngược về nghiệp vụ (hoàn tiền là giao dịch mới), phải idempotent, chịu được tới trước lệnh gốc, và phải thành công cuối cùng (thử lại, rồi xử lý tay). Điểm cộng: pivot transaction và sắp bước dễ thất bại lên trước; saga thiếu isolation và semantic lock.
:::

:::interview "Vì sao 2PC ít được dùng giữa các microservice? Outbox và CDC thay thế thế nào?"
2PC giữ khoá suốt hai vòng mạng, chặn khi coordinator chết, availability nhân lại, và HTTP, broker, cổng thanh toán không tham gia được. Outbox giải quyết dual write: ghi sự kiện vào bảng cùng transaction với dữ liệu, relay (polling hoặc CDC đọc WAL như Debezium) gửi sau; không mất, không ma, có thể trùng nên consumer idempotent; thứ tự giữ bằng đọc theo id và khoá message theo thực thể. Điểm cộng: replication slot của CDC và nguy cơ đầy đĩa, dọn bảng outbox.
:::

## Key takeaways

- 2PC giữ khoá suốt giao thức và chặn khi coordinator chết; giữa các microservice, saga cộng outbox là lựa chọn thực tế.
- Saga là chuỗi transaction cục bộ có bù trừ; sắp bước theo thứ tự bù trừ được, pivot, thử lại được, đưa bước dễ thất bại lên trước pivot.
- Orchestration hợp với quy trình nhiều bước và nhánh lỗi; choreography hợp với phản ứng phụ đơn giản.
- Saga không có isolation: thiết kế trạng thái trung gian (semantic lock) và quyết định người khác thấy gì trong lúc saga chạy.
- Outbox ghi sự kiện cùng transaction với dữ liệu; relay polling hoặc CDC gửi sau, at-least-once, nên mọi bước, bù trừ và consumer phải idempotent.
