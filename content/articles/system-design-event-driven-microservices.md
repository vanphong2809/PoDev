---
id: art-system-design-event-driven-microservices
slug: system-design-event-driven-microservices
title: "Microservice hướng sự kiện: loại sự kiện, hợp đồng schema, read model cục bộ và choreography"
summary: "Microservice giao tiếp bằng sự kiện: notification hay event-carried state, hợp đồng schema và tương thích, topic và khoá, read model có phiên bản, phát lại, khi nào choreography hỏng, tracing."
topic: system-design
subtopic: "Nâng cao"
level: advanced
readTimeMin: 39
tags: [event-driven, microservices, schema-registry, choreography, read-model, kafka]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-75, q-system-design-76]
relatedArticles: [system-design-message-queues, system-design-transactional-outbox]
---

Khi service A cần báo cho service B rằng "đơn hàng vừa được đặt", có hai cách: A gọi B ("hãy giữ hàng cho đơn này"), hoặc A công bố một sự thật ("đơn 5001 đã được đặt") và B tự quyết định làm gì. Cách thứ hai là nền của kiến trúc hướng sự kiện: các service không cần biết nhau, không cần cùng sống một lúc, và thêm một service mới quan tâm tới đơn hàng không phải sửa service đơn hàng. Đổi lại, hệ thống trở thành một mạng các luồng sự kiện mà không ai nhìn thấy toàn bộ, dữ liệu được sao chép khắp nơi, và một thay đổi nhỏ trong cấu trúc sự kiện có thể làm hỏng mười service. Bài này đi qua các quyết định thiết kế làm cho kiến trúc hướng sự kiện chạy tốt nhiều năm thay vì vài tháng.

## 1. Tổng quan: kiến trúc hướng sự kiện là gì và tại sao khó làm đúng

Mục này trả lời: kiến trúc hướng sự kiện khác gọi trực tiếp ở đâu, nó cho và lấy đi những gì, và khi nào nó là lựa chọn sai.

### 1.1 Vấn đề cần giải quyết

Hai năm sau khi chuyển sang microservice, **ShopNow** có khoảng 30 service. Lúc đầu chúng gọi nhau qua HTTP; dần dần, đội chuyển sang Kafka để giảm phụ thuộc. Bốn vấn đề lần lượt xuất hiện:

- **Chuỗi gọi đồng bộ dài.** Đặt hàng gọi đồng bộ inventory, pricing, loyalty, notification, analytics, fraud. Analytics chậm 3 giây là đặt hàng chậm 3 giây; notification chết là không đặt được hàng.
- **Sau khi chuyển sang sự kiện, một thay đổi schema làm hỏng 7 service.** Đội order đổi trường `total` (số nguyên đồng) thành `total: {amount, currency}` trong sự kiện `OrderPlaced`. Bảy consumer bắt đầu ném lỗi deserialize, partition bị chặn, hàng đợi lỗi đầy.
- **Một sự kiện, hàng chục lời gọi ngược.** Sự kiện `OrderPlaced` chỉ chứa `orderId`. Mỗi consumer nhận sự kiện lại gọi `GET /orders/{id}` để lấy chi tiết: order service nhận lượng đọc gấp 12 lần lượng ghi, và khi nó chậm, mọi consumer chậm theo. Sự phụ thuộc chưa hề mất đi.
- **Không ai biết một đơn hàng đi qua những đâu.** Một khiếu nại "điểm thưởng không được cộng" cần đọc log của 6 service để lần theo chuỗi sự kiện; một vòng sự kiện vô tình (loyalty phát `PointsAdded`, promotion phản ứng phát `VoucherIssued`, loyalty lại phản ứng với `VoucherIssued`...) chạy hai ngày mới bị phát hiện.

### 1.2 Kiến trúc hướng sự kiện là gì

**Kiến trúc hướng sự kiện** (event-driven architecture, EDA) là cách tổ chức hệ thống trong đó các service giao tiếp chủ yếu bằng việc **công bố sự kiện**: thông báo về những việc **đã xảy ra** trong phạm vi của mình (`OrderPlaced`, `PaymentCaptured`, `StockDepleted`). Service khác **đăng ký** nhận những sự kiện chúng quan tâm và tự phản ứng.

Ba khác biệt so với gọi trực tiếp:

| | Gọi trực tiếp (request/response) | Sự kiện |
|---|---|---|
| Bên gửi biết bên nhận | Có | Không |
| Hai bên cùng phải sống | Có | Không (broker lưu sự kiện) |
| Ý nghĩa | "Hãy làm việc này" (lệnh) | "Việc này đã xảy ra" (sự thật) |
| Kết quả | Bên gửi chờ kết quả | Bên gửi không chờ; bên nhận làm khi nào làm |

Một **sự kiện** khác một **lệnh** ở chỗ nó là **quá khứ** và **bất biến**: `OrderPlaced` không thể bị "từ chối", nó đã xảy ra rồi. Một service phát lệnh khoác áo sự kiện (`ReserveStockRequested` gửi cho đúng một service và chờ phản hồi) thực chất đang làm request/response qua broker, và nên được thiết kế như vậy.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới bảng tin của một khu chung cư. Ban quản lý dán thông báo "từ 8 giờ sáng mai cắt nước" lên bảng tin (công bố sự kiện). Mỗi hộ đọc và tự quyết định: hộ này tích nước, hộ kia ra ngoài ăn. Ban quản lý không cần biết có bao nhiêu hộ, hộ nào đọc, đọc lúc nào; hộ đi vắng về muộn vẫn đọc được thông báo cũ.

Phép so sánh đúng ở chỗ: bên công bố không biết bên đọc, bên đọc tự phản ứng, và thông báo còn đó cho người đọc muộn. Nó thiếu những gì làm EDA khó: nếu ban quản lý đổi cách viết thông báo (dùng "giờ G" thay vì "8 giờ"), nhiều hộ hiểu sai (hợp đồng schema); nếu thông báo chỉ ghi "có thay đổi về nước, hỏi ban quản lý" thì mọi hộ cùng gọi điện cho ban quản lý (sự kiện quá mỏng); và không ai biết hộ nào đã làm gì (quan sát).

**Vị trí trong hệ thống.**

```text
 Order service ──OrderPlaced──▶  Kafka topic "order-events" (key = orderId, có retention)
   (outbox)                         │            │            │             │
                                    ▼            ▼            ▼             ▼
                               Inventory     Loyalty     Notification   Analytics
                               (giữ hàng)  (read model  (email, push)  (kho dữ liệu)
                                            đơn của khách)
   Mỗi consumer: consumer group riêng, offset riêng, tốc độ riêng, có thể phát lại từ đầu
```

### 1.3 Dùng để làm gì

- **Tách các phản ứng phụ khỏi luồng chính:** đặt hàng xong thì cộng điểm, gửi email, cập nhật thống kê, không làm chậm đặt hàng.
- **Sao chép dữ liệu tới nơi cần đọc:** service tìm kiếm, gợi ý, báo cáo giữ bản sao dữ liệu sản phẩm và đơn hàng, cập nhật theo sự kiện, không gọi ngược.
- **Tích hợp thêm service mới không sửa service cũ:** một service phát hiện gian lận mới chỉ cần đăng ký `OrderPlaced`.
- **Ghi lại lịch sử nghiệp vụ:** luồng sự kiện là nhật ký những gì đã xảy ra, dùng để kiểm toán, phân tích, phát lại.
- **Hấp thụ đợt tải:** broker giữ sự kiện khi consumer chậm; consumer xử lý dần.

### 1.4 Vì sao chọn hướng sự kiện (và khi nào không)

| Tiêu chí | Gọi trực tiếp | Hướng sự kiện |
|---|---|---|
| Liên kết thời gian (cùng phải sống) | Chặt | Lỏng |
| Bên gửi phụ thuộc bên nhận | Có | Không (chỉ phụ thuộc hợp đồng sự kiện) |
| Thêm bên quan tâm mới | Sửa bên gửi | Chỉ thêm consumer |
| Nhất quán dữ liệu giữa các service | Đọc trực tiếp nguồn | Nhất quán sau (eventual) |
| Dễ lần theo luồng | Dễ (một stack trace, một trace) | Khó (luồng ẩn trong đăng ký) |
| Kết quả cho người dùng | Ngay | Sau (cần thiết kế UX chờ) |

**Khi nào không nên dùng sự kiện:**

- **Người gọi cần kết quả ngay để làm bước tiếp theo**: tính giá giỏ hàng, kiểm tra mã giảm giá. Đó là truy vấn; gọi trực tiếp (có timeout, fallback).
- **Luồng cần điều phối có thứ tự và bù trừ rõ ràng** (đặt hàng với thanh toán): choreography bằng sự kiện nhanh chóng thành mạng phản ứng khó hiểu; dùng saga orchestration (bài [Saga chuyên sâu](system-design-saga-deep-dive)).
- **Hệ thống nhỏ, một đội**: broker, schema registry, read model, tracing bất đồng bộ là chi phí lớn hơn lợi ích.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Message queue](system-design-message-queues) (queue, pub/sub, ack, thứ tự), [Transactional outbox](system-design-transactional-outbox) (phát sự kiện tin cậy).

- **Mục 2**: thuật ngữ và mô hình tư duy "sự kiện là API công khai".
- **Mục 3**: các loại sự kiện và lượng dữ liệu nên mang, hợp đồng schema và chế độ tương thích, thiết kế topic và khoá, read model cục bộ có phiên bản, phát lại và dựng lại, choreography khi nào hỏng, tracing qua broker.
- **Mục 4**: phong bì sự kiện cho ShopNow, tiến hoá schema an toàn với schema registry, read model đơn hàng ở loyalty, topic compacted cho dữ liệu tham chiếu, kiểm tra tương thích trong CI, tracing, danh mục sự kiện.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: metric, cảnh báo, phát lại an toàn.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn thiết kế được sự kiện như một API công khai có phiên bản, biết khi nào sự kiện nên mang đủ dữ liệu, xây được read model chịu được sự kiện trùng và đảo thứ tự, và nhận ra lúc choreography cần nhường chỗ cho orchestration.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy quan trọng nhất của EDA.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Domain event** | Sự kiện có ý nghĩa nghiệp vụ trong một service | `OrderPlaced` nội bộ order service |
| **Integration event** | Sự kiện công bố ra ngoài cho service khác, là hợp đồng công khai | `order.OrderPlaced.v1` trên Kafka |
| **Event notification** | Sự kiện mỏng: chỉ báo "có thay đổi", kèm id | `{orderId: 5001}` |
| **Event-carried state transfer** | Sự kiện mang đủ dữ liệu để consumer không phải gọi ngược | `{orderId, customerId, lines, total, version}` |
| **Schema registry** | Dịch vụ lưu và kiểm tra tương thích schema của sự kiện | Confluent Schema Registry, Apicurio |
| **Compatibility mode** | Quy tắc phiên bản schema mới phải tuân theo | `BACKWARD`, `FORWARD`, `FULL` |
| **Read model** (local projection) | Bản sao dữ liệu của service khác, dựng từ sự kiện, phục vụ đọc cục bộ | Bảng `order_view` ở loyalty |
| **Log compaction** | Kafka giữ bản ghi mới nhất cho mỗi key, xoá bản cũ | Topic `product-snapshots` |
| **Choreography** | Các service phản ứng với sự kiện của nhau, không có bộ điều phối | Order → Inventory → Shipping |
| **CloudEvents** | Đặc tả chung (CNCF) cho các thuộc tính phong bì sự kiện | `id`, `source`, `type`, `time` |

**Mô hình tư duy: sự kiện là API công khai, có người dùng mà bạn không biết.**

```text
 REST API:      bạn biết ai gọi (log, gateway), đổi API thì báo họ, có versioning
 Sự kiện:       bạn KHÔNG biết hết ai đang đọc (mọi consumer group), họ đọc cả sự kiện CŨ
                (phát lại từ đầu topic), và họ có thể đọc chậm hơn bạn nhiều ngày

 Hệ quả:
   1. Schema của sự kiện là hợp đồng: đổi trường = có thể phá consumer bạn không biết
   2. Sự kiện cũ vẫn tồn tại trong topic: consumer mới phải đọc được cả các phiên bản cũ
   3. Tên và ý nghĩa sự kiện phải ổn định như tên endpoint công khai
   4. Đặt trong danh mục (catalog) để biết sự kiện nào có, ai sở hữu, ai đọc
```

Sự cố "đổi `total` làm hỏng 7 service" của ShopNow là hệ quả trực tiếp của việc coi sự kiện là chi tiết nội bộ thay vì API công khai.

## 3. Cơ chế hoạt động

Mục này đi qua bảy cơ chế: các loại sự kiện, hợp đồng schema và tương thích, thiết kế topic và khoá, read model cục bộ, phát lại, giới hạn của choreography, và tracing qua broker.

### 3.1 Sự kiện mỏng hay sự kiện đầy đủ

Martin Fowler phân biệt các cách dùng sự kiện; hai cách phổ biến nhất quyết định lượng dữ liệu mỗi sự kiện mang:

**Event notification (sự kiện mỏng):** `{type: "OrderPlaced", orderId: 5001}`. Consumer cần chi tiết thì gọi ngược `GET /orders/5001`.

1. Ưu: sự kiện nhỏ, ít thay đổi schema; consumer luôn đọc dữ liệu mới nhất.
2. Nhược: mỗi sự kiện sinh N lời gọi ngược (N consumer); order service phải sống và chịu tải đó; mất lợi ích "không cần cùng sống"; khi gọi ngược, dữ liệu có thể đã đổi tiếp (consumer thấy trạng thái khác với trạng thái tại thời điểm sự kiện).

**Event-carried state transfer (sự kiện đầy đủ):** sự kiện mang đủ dữ liệu consumer cần: khách, các dòng hàng, tổng tiền, trạng thái, **phiên bản** của đơn.

1. Ưu: consumer không phụ thuộc order service khi xử lý; dữ liệu đúng như tại thời điểm sự kiện; consumer dựng được read model cục bộ.
2. Nhược: sự kiện lớn hơn; schema nhiều trường hơn nên nhiều cơ hội phá vỡ; dữ liệu bị sao chép khắp nơi (cần chú ý dữ liệu cá nhân).

Sự cố "12 lần lượng đọc" của ShopNow là hệ quả của sự kiện mỏng với nhiều consumer. Một điểm cân bằng phổ biến: sự kiện mang **đủ dữ liệu của chính thực thể đó** (đơn hàng và các dòng), nhưng không mang dữ liệu của thực thể khác (không nhúng toàn bộ hồ sơ khách; chỉ `customerId`).

Ngoài ra cần tách **domain event** (nội bộ service, có thể đổi tự do theo code) khỏi **integration event** (công bố ra ngoài, là hợp đồng). Order service có thể có 20 domain event nội bộ nhưng chỉ công bố 5 integration event đã được thiết kế cẩn thận. Outbox nhận integration event, không nhận domain event thô.

**Hệ quả thực tế:** integration event nên đủ để consumer xử lý mà không gọi ngược, mang phiên bản của thực thể, và được thiết kế như một API, không phải bản sao của entity nội bộ.

### 3.2 Hợp đồng schema và tương thích

Sự kiện được ghi một lần nhưng đọc bởi nhiều consumer, ở nhiều thời điểm, kể cả nhiều ngày sau. Đổi schema an toàn đòi hỏi quy tắc rõ ràng. **Schema registry** lưu mỗi phiên bản schema của một topic (Avro, Protobuf hoặc JSON Schema), và kiểm tra phiên bản mới theo **chế độ tương thích**:

| Chế độ | Schema mới đọc được dữ liệu cũ? | Schema cũ đọc được dữ liệu mới? | Thứ tự deploy an toàn |
|---|---|---|---|
| `BACKWARD` (mặc định của Confluent Schema Registry) | Có | Không chắc | Consumer trước, producer sau |
| `FORWARD` | Không chắc | Có | Producer trước, consumer sau |
| `FULL` | Có | Có | Thứ tự nào cũng được |
| `*_TRANSITIVE` | Như trên, so với **mọi** phiên bản cũ, không chỉ bản liền trước | | |

Các thay đổi an toàn và không an toàn (với Avro, cách hiểu tương tự cho Protobuf):

| Thay đổi | `BACKWARD` | `FORWARD` | `FULL` |
|---|---|---|---|
| Thêm trường **có giá trị mặc định** | An toàn | An toàn | An toàn |
| Thêm trường bắt buộc (không mặc định) | **Phá** | An toàn | Phá |
| Xoá trường có giá trị mặc định | An toàn | An toàn | An toàn |
| Xoá trường bắt buộc | An toàn | **Phá** | Phá |
| Đổi kiểu (`long` thành record) | **Phá** | **Phá** | Phá |
| Đổi tên trường | **Phá** (trừ khi có alias) | **Phá** | Phá |

Thay đổi của ShopNow (đổi `total: long` thành `total: {amount, currency}`) phá mọi chế độ. Cách đúng là **mở rộng rồi thu hẹp** (expand/contract), như với schema database:

1. Thêm trường mới `totalMoney: {amount, currency}` (có mặc định `null`), **giữ** `total`. Producer ghi cả hai.
2. Consumer chuyển dần sang đọc `totalMoney`.
3. Khi mọi consumer đã chuyển (danh mục sự kiện cho biết ai đọc), và mọi sự kiện cũ trong retention đã hết hạn (hoặc consumer xử lý được cả hai), bỏ `total` (ở mức `BACKWARD`, xoá trường cần nó có mặc định).

Với thay đổi không thể tương thích (đổi hẳn ý nghĩa), tạo **sự kiện mới** (`OrderPlaced.v2`, thường trên topic mới), chạy song song hai phiên bản trong thời gian chuyển đổi.

**Hệ quả thực tế:** schema registry với chế độ `BACKWARD_TRANSITIVE` hoặc `FULL_TRANSITIVE` cho integration event, kiểm tra trong CI trước khi merge; mọi thay đổi phá vỡ đi theo expand/contract hoặc phiên bản sự kiện mới.

### 3.3 Thiết kế topic và khoá

Ba quyết định thiết kế topic ảnh hưởng mọi consumer:

1. **Một topic cho mỗi loại aggregate** (`order-events` chứa `OrderPlaced`, `OrderPaid`, `OrderCancelled`) hay **một topic cho mỗi loại sự kiện** (`order-placed`, `order-cancelled`)?
   - Theo aggregate: mọi sự kiện của một đơn nằm cùng topic, cùng partition (cùng key), **giữ được thứ tự** giữa chúng. Consumer chỉ quan tâm `OrderCancelled` vẫn phải đọc (và bỏ qua) các loại khác.
   - Theo loại sự kiện: consumer chỉ đọc đúng thứ cần, nhưng **mất thứ tự** giữa `OrderPlaced` và `OrderCancelled` của cùng đơn (hai topic, hai luồng độc lập).
   - Khi consumer cần thứ tự giữa các sự kiện của cùng thực thể (rất thường gặp), chọn theo aggregate.
2. **Khoá (key)** của message: luôn là id của aggregate, để mọi sự kiện của một thực thể vào cùng partition và giữ thứ tự. Khoá theo khách hàng (`customerId`) hợp khi consumer cần thứ tự theo khách.
3. **Số partition**: giới hạn trên của số consumer song song trong một group; tăng partition về sau làm thay đổi ánh xạ key → partition (thứ tự của một key có thể bị ảnh hưởng trong lúc chuyển). Chọn dư từ đầu (theo thông lượng dự kiến của consumer chậm nhất).

Một loại topic đặc biệt: **topic compacted** (`cleanup.policy=compact`). Kafka giữ **bản ghi mới nhất cho mỗi key**, xoá dần các bản cũ. Topic `product-snapshots` (key = productId, value = toàn bộ thông tin sản phẩm hiện tại) cho phép một consumer mới đọc từ đầu và có ngay **trạng thái hiện tại** của mọi sản phẩm, mà không phải đọc toàn bộ lịch sử thay đổi. Message có value `null` (tombstone) báo "sản phẩm đã xoá", và cuối cùng cũng bị xoá.

**Hệ quả thực tế:** topic theo aggregate với key là id aggregate là mặc định cho sự kiện nghiệp vụ; topic compacted cho dữ liệu tham chiếu mà consumer cần "trạng thái hiện tại" (sản phẩm, cấu hình, danh mục).

### 3.4 Read model cục bộ

Thay vì gọi ngược order service, loyalty giữ một **read model**: bảng `order_view` chứa những trường đơn hàng mà loyalty cần, cập nhật theo sự kiện. Sơ đồ dưới đây theo ba sự kiện của đơn 5001 tới loyalty, trong đó một sự kiện tới trùng và một sự kiện tới muộn.

```flow
title: Read model đơn hàng ở loyalty với sự kiện trùng và đảo thứ tự
actors: Kafka order-events, Loyalty consumer, order_view (loyalty DB)
Kafka order-events -> Loyalty consumer: OrderPlaced v1 (5001)
Loyalty consumer -> order_view (loyalty DB): upsert 5001 PLACED v1 | Chèn mới.
Kafka order-events -> Loyalty consumer: OrderShipped v3 (5001) | Thứ tự trong partition đã được giữ ở Kafka, nhưng v2 bị một relay cũ gửi muộn.
Loyalty consumer -> order_view (loyalty DB): upsert ... WHERE version < 3 | Cập nhật: SHIPPED v3.
Kafka order-events -> Loyalty consumer: OrderPaid v2 (5001), tới muộn
Loyalty consumer -> order_view (loyalty DB): upsert ... WHERE version < 2 | Không cập nhật: đang là v3.
Kafka order-events -> Loyalty consumer: OrderShipped v3 (giao lại sau rebalance)
Loyalty consumer -> order_view (loyalty DB): upsert ... WHERE version < 3 | Không cập nhật: trùng.
note: Kết quả cuối luôn là trạng thái của phiên bản cao nhất, bất kể trùng hay đảo thứ tự
```

Các bước của một consumer cập nhật read model:

1. Nhận sự kiện có **phiên bản** của aggregate (tăng mỗi lần aggregate đổi, ví dụ cột `@Version` của JPA ở order service).
2. Upsert vào read model **với điều kiện** phiên bản mới lớn hơn phiên bản đang có. Đã chạy thử trên PostgreSQL 16 với chuỗi v1, v3, v2, v3: kết quả lần lượt PLACED v1, SHIPPED v3, **giữ** SHIPPED v3 (v2 tới muộn bị bỏ qua), **giữ** SHIPPED v3 (v3 trùng bị bỏ qua).
3. Commit offset sau khi upsert commit.

Thao tác "đặt trạng thái theo phiên bản" này **tự idempotent**: không cần bảng inbox (bài [Transactional outbox](system-design-transactional-outbox) giải thích khi nào cần inbox: thao tác cộng dồn).

Read model chỉ chứa những gì consumer cần (loyalty cần khách, tổng tiền, trạng thái; không cần địa chỉ giao hàng), và là dữ liệu **dẫn xuất**: dựng lại được từ topic (mục 3.5). Nó luôn **trễ** hơn nguồn một chút: loyalty có thể thấy đơn ở `PLACED` trong khi order service đã ở `PAID`. Thiết kế nghiệp vụ phải chấp nhận điều đó (cộng điểm khi thấy `DELIVERED`, không cần biết các bước giữa).

**Hệ quả thực tế:** consumer giữ read model cục bộ cập nhật theo phiên bản: không gọi ngược, chịu trùng và đảo thứ tự, và xử lý được khi service nguồn đang chết.

### 3.5 Phát lại và dựng lại

Một lợi thế lớn của sự kiện lưu trong log (Kafka) là **phát lại**: consumer có thể đọc lại từ một offset cũ hoặc từ đầu.

Các bước dựng lại một read model (ví dụ sau khi sửa lỗi tính toán):

1. Tạo bảng read model mới (`order_view_v2`) bên cạnh bảng đang dùng.
2. Chạy một consumer group **mới** đọc từ đầu topic (hoặc từ thời điểm cần), ghi vào bảng mới.
3. Khi consumer mới bắt kịp (lag gần 0), chuyển ứng dụng sang đọc bảng mới; dừng consumer cũ.
4. Xoá bảng cũ.

Ba điều kiện để phát lại được:

- **Retention đủ dài** (hoặc topic compacted): sự kiện cũ phải còn trong topic. Retention 7 ngày nghĩa là không dựng lại được dữ liệu cũ hơn; với dữ liệu cần dựng lại từ đầu, dùng topic compacted chứa trạng thái hiện tại, hoặc lưu sự kiện vào kho lâu dài (object storage) để phát lại.
- **Consumer đọc được mọi phiên bản schema cũ** còn trong topic (mục 3.2).
- **Phát lại không gây tác động bên ngoài lần nữa**: consumer gửi email, gọi API thanh toán không được phát lại ngây thơ. Tách consumer "cập nhật read model" (phát lại an toàn) khỏi consumer "tác động ra ngoài" (chỉ xử lý sự kiện mới, có idempotency theo `message_id` lâu dài).

**Hệ quả thực tế:** thiết kế consumer sao cho phát lại là thao tác vận hành bình thường: read model dẫn xuất, idempotent, đọc được schema cũ; tác động ra ngoài tách riêng.

### 3.6 Choreography khi nào hỏng

Choreography (các service phản ứng với sự kiện của nhau) hoạt động tốt với **phản ứng phụ độc lập**: `OrderPlaced` → loyalty, notification, analytics; mỗi consumer làm việc của mình, không ai chờ ai, không cần quay lui.

Nó hỏng khi dùng để điều phối **một quy trình có thứ tự và bù trừ**:

1. **Luồng ẩn**: quy trình đặt hàng nằm rải trong đăng ký của 5 service; không có chỗ nào để đọc "các bước là gì". Thêm một bước nghĩa là sửa nhiều service.
2. **Trạng thái quy trình không có chủ**: "đơn 5001 đang ở bước nào" phải suy ra từ việc service nào đã phát sự kiện nào.
3. **Vòng sự kiện**: service A phản ứng với sự kiện của B bằng cách phát sự kiện mà B lại phản ứng; vòng loyalty–promotion của ShopNow chạy hai ngày.
4. **Bù trừ phân tán**: khi bước 4 thất bại, ai phát sự kiện bù trừ cho bước 1, 2, 3? Mỗi service phải biết về các thất bại của service khác.

Quy tắc thực tế: **choreography cho thông báo, orchestration cho quy trình**. Đặt hàng (có thanh toán, bù trừ) là một saga orchestration; sau khi đơn `CONFIRMED`, sự kiện `OrderConfirmed` được công bố cho mọi phản ứng phụ bằng choreography. Bài [Saga và transactional outbox](system-design-saga-outbox) so sánh hai cách ở mức saga.

Chống vòng sự kiện: mỗi sự kiện mang `causationId` (id sự kiện gây ra nó) và `correlationId` (id của luồng gốc); consumer không phản ứng với sự kiện mà chính nó (trực tiếp hoặc gián tiếp) đã gây ra, hoặc giới hạn độ sâu chuỗi; và danh mục sự kiện vẽ được đồ thị "ai phát gì, ai nghe gì" để phát hiện vòng.

**Hệ quả thực tế:** khi thấy một chuỗi choreography dài hơn hai, ba bước với bù trừ, đó là dấu hiệu cần một orchestrator.

### 3.7 Tracing qua broker

Trong hệ thống đồng bộ, distributed tracing nối các span qua header HTTP. Với sự kiện, span của producer và span của consumer cách nhau một broker và có thể cách nhau nhiều giờ. Cách nối:

1. Producer ghi trace context (W3C `traceparent`) vào **header** của message (với outbox: lưu trong cột `headers`, relay chép sang header Kafka).
2. Consumer đọc header, tạo span xử lý là **con** (hoặc **link**, với xử lý theo lô) của span producer.
3. Công cụ tracing (OpenTelemetry, Jaeger, Tempo) hiển thị luồng: request đặt hàng → ghi outbox → relay gửi → loyalty xử lý → loyalty phát `PointsAdded` → notification gửi email.

Spring Boot 3 với Micrometer Observation tự làm việc này cho `KafkaTemplate` và `@KafkaListener` khi bật `spring.kafka.template.observation-enabled` và `spring.kafka.listener.observation-enabled`. Với outbox, cần tự lưu và khôi phục header vì đoạn "ghi DB → relay" không phải lời gọi Kafka trực tiếp.

Bên cạnh tracing, **correlationId** trong payload (hoặc header) cho phép tìm mọi sự kiện của một đơn hàng bằng một truy vấn log, kể cả khi trace đã hết hạn lưu.

**Hệ quả thực tế:** "lần theo một đơn qua 6 service" là yêu cầu thiết kế, không phải việc làm sau: header trace, correlation/causation id trong phong bì, và log có cấu trúc chứa các id đó.

## 4. Sử dụng trong thực tế

Mục này sửa bốn vấn đề của ShopNow ở mục 1.1. Code dùng Java 21, Spring Boot 3.x, Spring for Apache Kafka, PostgreSQL; câu upsert có phiên bản đã chạy thử trên PostgreSQL 16.

### 4.1 Phong bì sự kiện chung

Bối cảnh: mọi integration event của ShopNow dùng chung một phong bì (envelope), theo các thuộc tính của CloudEvents, để mọi consumer biết sự kiện là gì, từ đâu, phiên bản nào, thuộc luồng nào.

```java
import java.time.Instant;
import java.util.UUID;

public record EventEnvelope<T>(
        UUID id,                    // message id duy nhất: inbox, chống trùng
        String type,                // "shopnow.order.OrderPlaced"
        int schemaVersion,          // phiên bản schema của data
        String source,              // "order-service"
        Instant time,               // thời điểm sự việc xảy ra (không phải thời điểm gửi)
        String subject,             // id aggregate: "5001"
        long aggregateVersion,      // phiên bản aggregate sau thay đổi: read model so sánh
        String correlationId,       // luồng gốc (ví dụ checkout id)
        String causationId,         // id sự kiện/lệnh gây ra sự kiện này
        T data) {}

public record OrderPlacedV1(long orderId, long customerId, List<Line> lines,
                            long totalVnd, String status) {
    public record Line(String sku, int quantity, long unitPriceVnd) {}
}
```

Các quyết định:

- **`aggregateVersion`** đi cùng mọi sự kiện: điều kiện để read model chịu được đảo thứ tự (mục 3.4).
- **`time` là thời điểm sự việc**, lấy từ transaction nghiệp vụ, không phải lúc relay gửi.
- **`OrderPlacedV1` mang đủ dữ liệu đơn hàng** (event-carried state) nhưng không nhúng hồ sơ khách (chỉ `customerId`).
- **Tên `type` có không gian tên** (`shopnow.order.`) để không trùng giữa các đội.

### 4.2 Tiến hoá schema an toàn với schema registry

Bối cảnh: sửa sự cố đổi `total` làm hỏng 7 service. ShopNow dùng Avro với schema registry, chế độ `BACKWARD_TRANSITIVE` cho mọi topic sự kiện.

Schema hiện tại và thay đổi theo kiểu mở rộng (thêm trường có mặc định, giữ trường cũ):

```json
{
  "type": "record", "name": "OrderPlaced", "namespace": "vn.shopnow.order",
  "fields": [
    {"name": "orderId",    "type": "long"},
    {"name": "customerId", "type": "long"},
    {"name": "totalVnd",   "type": "long", "doc": "Giữ lại trong giai đoạn chuyển đổi"},
    {"name": "totalMoney", "type": ["null", {
        "type": "record", "name": "Money",
        "fields": [{"name": "amountMinor", "type": "long"}, {"name": "currency", "type": "string"}]
      }], "default": null}
  ]
}
```

Đặt chế độ tương thích cho subject của topic (REST API của schema registry):

```bash
curl -X PUT -H "Content-Type: application/vnd.schemaregistry.v1+json" \
  --data '{"compatibility": "BACKWARD_TRANSITIVE"}' \
  http://schema-registry:8081/config/order-events-value
```

Các bước chuyển đổi:

1. Producer ghi cả `totalVnd` và `totalMoney`. Schema mới được registry chấp nhận vì trường mới có mặc định.
2. Consumer cập nhật code đọc `totalMoney` nếu có, rơi về `totalVnd` nếu `null` (sự kiện cũ).
3. Danh mục sự kiện (mục 4.6) xác nhận mọi consumer đã chuyển; chờ hết retention của sự kiện cũ (hoặc mọi consumer đã xử lý được cả hai).
4. Bỏ `totalVnd`: để được chấp nhận ở `BACKWARD`, trường bị xoá phải có mặc định, nên bước trước đó là thêm `"default": 0` cho `totalVnd` (một phiên bản trung gian).

Sơ đồ dưới đây so sánh hai cách thay đổi trên cùng topic: cách đổi kiểu tại chỗ (bị chặn) và cách mở rộng (được chấp nhận và consumer cũ vẫn chạy).

```flow
title: Thay đổi schema phá vỡ bị registry chặn, thay đổi mở rộng đi qua an toàn
actors: Order service (producer), Schema registry, Kafka order-events, Loyalty (consumer cũ)
Order service (producer) -> Schema registry: đăng ký v3: totalVnd đổi từ long sang record | Chế độ BACKWARD_TRANSITIVE.
Schema registry -x Order service (producer): 409: không tương thích với v1, v2 | Bị chặn ngay ở CI hoặc lần gửi đầu trên môi trường test.
Order service (producer) -> Schema registry: đăng ký v3: giữ totalVnd, thêm totalMoney mặc định null
Schema registry --> Order service (producer): id schema mới | Thêm trường có mặc định: tương thích.
Order service (producer) -> Kafka order-events: OrderPlaced theo v3 (cả totalVnd và totalMoney)
Kafka order-events -> Loyalty (consumer cũ): sự kiện v3 | Consumer chưa cập nhật, đọc bằng schema cũ.
Loyalty (consumer cũ) -> Loyalty (consumer cũ): bỏ qua totalMoney, đọc totalVnd như cũ | Không lỗi deserialize, không chặn partition.
note: Khi mọi consumer đã chuyển sang totalMoney và sự kiện cũ hết retention, mới bỏ totalVnd
```

Điểm mấu chốt của sơ đồ: consumer cũ không phải deploy cùng lúc với producer. Với Avro, consumer đọc bằng schema nó biết (reader schema) và schema của bản ghi (writer schema, lấy từ registry theo id trong message); trường không có trong reader schema bị bỏ qua. Nhờ vậy, đội order deploy khi sẵn sàng, mỗi đội consumer chuyển sang trường mới theo lịch của mình, và việc dọn trường cũ chỉ cần một danh sách consumer còn đọc nó.

Nếu đội vẫn cố đẩy schema đổi kiểu `totalVnd: long` thành record, registry **từ chối** đăng ký schema; với producer dùng serializer tự đăng ký schema, lần gửi đầu tiên thất bại ngay trên môi trường test, không bao giờ tới consumer.

### 4.3 Read model đơn hàng ở loyalty

Bối cảnh: sửa sự cố "12 lần lượng đọc". Loyalty không gọi `GET /orders/{id}` nữa; nó giữ `order_view` cập nhật theo sự kiện.

```sql
CREATE TABLE order_view (
    order_id     bigint PRIMARY KEY,
    customer_id  bigint NOT NULL,
    total_vnd    bigint NOT NULL,
    status       varchar(20) NOT NULL,
    version      bigint NOT NULL,             -- aggregateVersion của sự kiện cuối đã áp dụng
    updated_at   timestamptz NOT NULL DEFAULT now()
);
```

```java
@KafkaListener(topics = "order-events", groupId = "loyalty-order-view")
void project(ConsumerRecord<String, EventEnvelope<OrderSnapshot>> rec) {
    var e = rec.value();
    int applied = jdbc.sql("""
            insert into order_view(order_id, customer_id, total_vnd, status, version)
            values (:id, :customer, :total, :status, :version)
            on conflict (order_id) do update
               set customer_id = excluded.customer_id, total_vnd = excluded.total_vnd,
                   status = excluded.status, version = excluded.version, updated_at = now()
             where order_view.version < excluded.version          -- bỏ qua sự kiện trùng hoặc cũ
            """)
        .param("id", e.data().orderId()).param("customer", e.data().customerId())
        .param("total", e.data().totalVnd()).param("status", e.data().status())
        .param("version", e.aggregateVersion()).update();
    if (applied == 0) metrics.counter("order_view_stale_events").increment();
}
```

Ở đây giả sử mọi sự kiện của đơn mang **toàn bộ** trạng thái đơn (`OrderSnapshot`), nên upsert theo phiên bản là đủ. Nếu một số sự kiện chỉ mang phần thay đổi (ví dụ `OrderAddressChanged` chỉ có địa chỉ), áp dụng chúng cần đúng thứ tự, và sự kiện có phiên bản không liền kề (thiếu v2 trong khi đang ở v1) phải được giữ lại chờ hoặc kích hoạt đồng bộ lại từ nguồn. Đó là một lý do để ưu tiên sự kiện mang trạng thái đầy đủ cho các consumer dựng read model.

Phần cộng điểm (tác động ra ngoài theo nghĩa cộng dồn) là một consumer **khác**, dùng inbox (bài [Transactional outbox](system-design-transactional-outbox), mục 4.5), và chỉ phản ứng với `OrderDelivered`. Tách hai consumer cho phép phát lại `loyalty-order-view` từ đầu mà không cộng điểm lần nữa (mục 3.5).

### 4.4 Topic compacted cho dữ liệu sản phẩm

Bối cảnh: 6 service cần thông tin sản phẩm (tên, danh mục, trạng thái bán). Thay vì mỗi service gọi catalog, catalog công bố trạng thái hiện tại của từng sản phẩm lên một topic compacted.

```bash
kafka-topics.sh --bootstrap-server kafka:9092 --create --topic product-snapshots \
  --partitions 12 --replication-factor 3 \
  --config cleanup.policy=compact \
  --config min.compaction.lag.ms=3600000 \
  --config delete.retention.ms=86400000
```

Mỗi lần sản phẩm đổi, catalog gửi message key = `productId`, value = toàn bộ thông tin hiện tại (qua outbox). Sản phẩm bị xoá: gửi value `null` (tombstone). Kafka giữ bản mới nhất cho mỗi key; `min.compaction.lag.ms` giữ các bản ghi mới ít nhất một giờ trước khi được nén, `delete.retention.ms` giữ tombstone một ngày để consumer kịp thấy việc xoá.

Một service mới (ví dụ dịch vụ gợi ý) dựng bản sao danh mục sản phẩm bằng cách đọc topic từ đầu: nó nhận khoảng một bản ghi cho mỗi sản phẩm còn tồn tại, không phải toàn bộ lịch sử thay đổi của hai năm. Compaction không xảy ra tức thì (Kafka nén theo đoạn log đã đóng), nên consumer vẫn có thể thấy vài bản cũ của cùng một key và phải áp dụng theo thứ tự (trong partition, thứ tự được giữ).

### 4.5 Kiểm tra tương thích và hợp đồng trong CI

Bối cảnh: sự cố schema được phát hiện trên production; đưa kiểm tra về pull request.

Hai lớp kiểm tra:

1. **Tương thích schema**: plugin build (ví dụ plugin Maven của schema registry) gửi schema mới tới registry ở chế độ "test compatibility" trong pipeline của producer; không tương thích thì build thất bại.
2. **Hợp đồng do consumer định nghĩa** (consumer-driven contract): mỗi consumer viết một hợp đồng nhỏ "tôi cần sự kiện `OrderPlaced` có `orderId` kiểu số và `totalMoney.amountMinor`"; pipeline của producer chạy mọi hợp đồng của consumer với sự kiện mẫu do producer sinh ra. Pact hỗ trợ dạng này cho message (message pact). Lớp này bắt được thay đổi **ngữ nghĩa** mà schema registry không bắt (ví dụ `totalVnd` đổi từ "tổng trước giảm giá" thành "tổng sau giảm giá", cùng kiểu `long`).

Với ShopNow, kiểm tra tương thích chặn được sự cố đổi kiểu `total` ngay ở pull request; hợp đồng của consumer bắt được lần đội order định đổi ý nghĩa trường `status` (thêm giá trị mới mà consumer chưa xử lý).

### 4.6 Danh mục sự kiện, tracing và chống vòng

Bối cảnh: sửa vấn đề "không ai biết đơn đi qua đâu" và vòng loyalty–promotion.

**Danh mục sự kiện** (event catalog): mỗi integration event có một trang mô tả: tên, đội sở hữu, ý nghĩa nghiệp vụ, schema các phiên bản, topic, key, consumer group nào đang đọc (lấy tự động từ Kafka: danh sách group có offset trên topic). Đặc tả AsyncAPI là một định dạng phổ biến để mô tả kênh và message, sinh được tài liệu.

**Tracing**: bật observation cho Kafka trong mọi service:

```yaml
spring:
  kafka:
    template:
      observation-enabled: true
    listener:
      observation-enabled: true
management:
  tracing:
    sampling:
      probability: 0.1
```

Relay của outbox chép cột `headers` (chứa `traceparent` lúc ghi) sang header Kafka, để span của relay và consumer nối với span của request đặt hàng gốc.

**Chống vòng**: mọi consumer khi phát sự kiện mới đặt `causationId` = id sự kiện đã gây ra nó và giữ nguyên `correlationId`. Một bộ lọc chung ở consumer bỏ qua (và cảnh báo) sự kiện có chuỗi nhân quả dài hơn ngưỡng (ví dụ 10), hoặc sự kiện mà `source` của chính consumer đã xuất hiện trong chuỗi. Vòng loyalty–promotion bị chặn ở vòng thứ hai và sinh cảnh báo thay vì chạy hai ngày.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây là lý do nhiều hệ thống hướng sự kiện "trông như decoupled" nhưng thực ra liên kết chặt hơn cả gọi trực tiếp.

### 5.1 Thay đổi schema phá vỡ consumer

- **Triệu chứng:** sau một lần deploy của producer, nhiều consumer ném lỗi deserialize, partition bị chặn, DLQ đầy.
- **Nguyên nhân:** sự kiện được coi là chi tiết nội bộ; đổi kiểu, đổi tên, thêm trường bắt buộc mà không kiểm tra tương thích (mục 3.2).
- **Cách phát hiện:** lỗi deserialize trên consumer ngay sau deploy producer; schema registry từ chối (nếu có).
- **Cách sửa:** schema registry với `*_TRANSITIVE`, kiểm tra trong CI; expand/contract; sự kiện phiên bản mới cho thay đổi không tương thích.

### 5.2 Sự kiện mỏng sinh lời gọi ngược hàng loạt

- **Triệu chứng:** service nguồn nhận lượng đọc tăng tỉ lệ với số consumer; khi nó chậm, mọi consumer chậm; "decoupling" không có thật.
- **Nguyên nhân:** event notification chỉ mang id; mỗi consumer gọi ngược để lấy dữ liệu (mục 3.1).
- **Cách phát hiện:** tracing cho thấy mỗi sự kiện kéo theo N lời gọi `GET` tới service nguồn.
- **Cách sửa:** event-carried state cho dữ liệu của chính aggregate; read model cục bộ ở consumer.

### 5.3 Read model sai do trùng và đảo thứ tự

- **Triệu chứng:** trạng thái trong read model "lùi lại" (đơn từ SHIPPED về PAID), hoặc số liệu cộng dồn sai sau rebalance.
- **Nguyên nhân:** consumer ghi đè không điều kiện; thao tác cộng dồn không có inbox; sự kiện không mang phiên bản (mục 3.4).
- **Cách phát hiện:** so read model với nguồn bằng lấy mẫu; metric sự kiện "cũ" bị bỏ qua bằng 0 (dấu hiệu chưa kiểm tra phiên bản).
- **Cách sửa:** `aggregateVersion` trong mọi sự kiện; upsert có điều kiện phiên bản; inbox cho thao tác cộng dồn.

### 5.4 Choreography cho quy trình có bù trừ

- **Triệu chứng:** không trả lời được "đơn này đang ở bước nào"; thêm một bước phải sửa nhiều service; vòng sự kiện; bù trừ bị sót.
- **Nguyên nhân:** quy trình nhiều bước được ghép từ các phản ứng sự kiện thay vì có bộ điều phối (mục 3.6).
- **Cách phát hiện:** đồ thị phát/nghe trong danh mục sự kiện có chuỗi dài hoặc vòng; sự cố cần đọc log nhiều service mới hiểu.
- **Cách sửa:** saga orchestration cho quy trình; choreography chỉ cho phản ứng phụ; causation id và giới hạn chuỗi.

:::pitfall Phát lại consumer có tác động ra ngoài
Reset offset của một consumer gửi email, gọi API đối tác hoặc cộng điểm về đầu topic để "dựng lại dữ liệu" sẽ gửi lại mọi email và cộng lại mọi điểm. Tách consumer dựng read model (phát lại an toàn) khỏi consumer tác động ra ngoài (idempotent lâu dài theo `message_id`, không bao giờ phát lại ngây thơ).
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn thiết kế chính.

**Loại sự kiện:**

| Tiêu chí | Event notification | Event-carried state transfer |
|---|---|---|
| Kích thước | Nhỏ | Lớn hơn |
| Consumer phụ thuộc service nguồn khi xử lý | Có (gọi ngược) | Không |
| Dữ liệu tại thời điểm sự kiện | Không (đọc trạng thái hiện tại) | Có |
| Thay đổi schema | Ít | Nhiều hơn, cần quản lý chặt |
| Dữ liệu cá nhân lan rộng | Ít | Nhiều hơn |
| Hợp khi | Ít consumer, dữ liệu nhạy cảm | Nhiều consumer, cần read model |

**Topic:**

| Thiết kế | Thứ tự trong aggregate | Consumer đọc thừa | Hợp khi |
|---|---|---|---|
| Theo aggregate (`order-events`) | Giữ | Có | Mặc định cho sự kiện nghiệp vụ |
| Theo loại sự kiện | Mất | Không | Sự kiện độc lập, không cần thứ tự |
| Compacted (`product-snapshots`) | Giữ (bản mới nhất) | Không | Dữ liệu tham chiếu, cần trạng thái hiện tại |

**Giao tiếp:**

| Tình huống | Cách |
|---|---|
| Cần kết quả ngay | Gọi trực tiếp (truy vấn) |
| Quy trình nhiều bước có bù trừ | Saga orchestration |
| Phản ứng phụ, cập nhật bản sao | Sự kiện (choreography) |

**Cây quyết định nhanh:**

```text
Service A cần service B biết/làm gì đó?
├─ A cần kết quả để đi tiếp          → gọi trực tiếp (có timeout, fallback)
├─ Là một bước của quy trình có bù trừ → lệnh từ orchestrator (saga)
└─ A chỉ công bố việc đã xảy ra       → integration event
     ├─ Đủ dữ liệu của aggregate + aggregateVersion, phong bì chung (id, type, correlation, causation)
     ├─ Topic theo aggregate, key = aggregate id; dữ liệu tham chiếu → topic compacted
     ├─ Schema registry *_TRANSITIVE + kiểm tra trong CI; đổi phá vỡ → expand/contract hoặc v2
     └─ Consumer: read model upsert theo phiên bản; tác động ra ngoài tách riêng, có inbox
```

## 7. Vận hành production

Mục này nêu metric, cảnh báo và quy trình cho hệ thống hướng sự kiện.

**Metric:**

| Metric | Ý nghĩa | Cảnh báo |
|---|---|---|
| Consumer lag (theo group, partition) | Consumer theo kịp không | Lag tăng liên tục; hoặc theo thời gian (sự kiện cũ nhất chưa xử lý) |
| Độ trễ đầu-cuối (từ `time` của sự kiện tới lúc consumer áp dụng) | Read model trễ bao lâu | Vượt mục tiêu (ví dụ 5 giây) |
| Tỉ lệ lỗi deserialize | Vấn đề schema | Bất kỳ lần nào sau deploy |
| Số sự kiện bị bỏ qua vì cũ/trùng | Dấu hiệu trùng/đảo thứ tự | Tăng vọt (relay hoặc rebalance có vấn đề) |
| Độ dài chuỗi nhân quả | Vòng sự kiện | Vượt ngưỡng |
| Tình trạng schema registry | Producer/consumer cần nó để serialize | Không truy cập được |

**Schema registry là phụ thuộc quan trọng**: serializer cache schema theo id nên registry ngắn hạn không truy cập được thường không làm consumer đang chạy dừng, nhưng producer gửi schema mới hoặc consumer mới khởi động sẽ lỗi. Chạy registry nhiều instance, có backup cho topic lưu schema (`_schemas`).

**Phát lại an toàn (runbook dựng lại read model):**

1. Xác nhận consumer cần dựng lại là loại "dẫn xuất" (không tác động ra ngoài).
2. Tạo bảng mới và consumer group mới (không reset group đang chạy).
3. Chạy tới khi lag về gần 0; so mẫu giữa bảng mới, bảng cũ và nguồn.
4. Chuyển đọc sang bảng mới; dừng group cũ; xoá bảng cũ sau một thời gian.

**Quản lý thay đổi sự kiện:** mọi thay đổi integration event đi qua review của đội sở hữu cùng danh sách consumer từ danh mục; thông báo thời gian ngừng hỗ trợ trường cũ; theo dõi consumer group nào còn đọc phiên bản cũ trước khi bỏ.

## 8. Góc phỏng vấn

Câu hỏi về EDA thường bắt đầu "vì sao dùng Kafka giữa các service" rồi đi vào hợp đồng và nhất quán. Người phỏng vấn muốn thấy bạn biết cái giá của decoupling.

:::interview "Khi nào bạn dùng sự kiện thay vì gọi API giữa các microservice? Thiết kế sự kiện thế nào?"
**Cấu trúc câu trả lời:**

1. Sự kiện cho việc "đã xảy ra" mà bên gửi không cần kết quả: phản ứng phụ, sao chép dữ liệu; gọi trực tiếp khi cần kết quả; orchestration cho quy trình có bù trừ.
2. Integration event là API công khai: phong bì chung (id, type, source, time, subject, aggregateVersion, correlation/causation), schema có registry và chế độ tương thích transitive, kiểm tra trong CI.
3. Event-carried state cho dữ liệu của aggregate để consumer không gọi ngược; topic theo aggregate, key = aggregate id.
4. Consumer: read model upsert theo phiên bản (chịu trùng và đảo thứ tự), inbox cho thao tác cộng dồn, tách consumer tác động ra ngoài khỏi consumer dẫn xuất.
5. Phát sự kiện qua outbox.

**Điểm cộng:** expand/contract cho thay đổi schema; topic compacted cho dữ liệu tham chiếu; tracing qua header; danh mục sự kiện; nhận ra choreography dài là dấu hiệu cần orchestrator.

**Câu trả lời bị trừ điểm:** "dùng Kafka để các service decoupled" mà không nói tới hợp đồng schema và nhất quán sau.
:::

:::interview "Bạn cần đổi kiểu một trường trong sự kiện mà 10 service đang đọc. Làm thế nào?"
**Trả lời:** không đổi tại chỗ. Thêm trường mới có giá trị mặc định (tương thích với chế độ `BACKWARD`/`FULL`), producer ghi cả trường cũ và mới; consumer chuyển dần sang trường mới, vẫn đọc được sự kiện cũ; dùng danh mục sự kiện hoặc thông tin consumer group để biết ai còn đọc trường cũ; chờ mọi consumer chuyển và sự kiện cũ hết retention (hoặc consumer xử lý được cả hai) rồi mới bỏ trường cũ. Thay đổi không thể tương thích thì tạo sự kiện phiên bản mới trên topic mới và chạy song song. Schema registry chặn thay đổi phá vỡ ngay ở CI.

**Câu trả lời bị trừ điểm:** "báo các đội rồi deploy cùng lúc".
:::

## Key takeaways

- Sự kiện là việc đã xảy ra và là API công khai có người đọc bạn không biết; thiết kế, phiên bản và lập danh mục như API.
- Event-carried state cho dữ liệu của aggregate để consumer không gọi ngược; mang `aggregateVersion` trong mọi sự kiện.
- Schema registry với chế độ tương thích transitive, kiểm tra trong CI; thay đổi phá vỡ đi theo expand/contract hoặc phiên bản mới.
- Topic theo aggregate với key là id aggregate để giữ thứ tự; topic compacted cho dữ liệu tham chiếu.
- Read model upsert theo phiên bản chịu được trùng và đảo thứ tự; consumer tác động ra ngoài tách riêng để phát lại an toàn.
- Choreography cho phản ứng phụ, orchestration cho quy trình; tracing qua header và causation id để lần theo và chống vòng.
