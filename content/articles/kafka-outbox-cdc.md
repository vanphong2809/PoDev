---
id: art-kafka-outbox-cdc
slug: kafka-outbox-cdc
title: "Outbox và CDC với Debezium: phát sự kiện Kafka không mất, không lệch database"
summary: "Vì sao lưu database rồi gửi Kafka là dual write; transactional outbox với polling publisher và CDC; Debezium trên Kafka Connect: WAL PostgreSQL, replication slot, snapshot, outbox event router, gửi lặp và vận hành."
topic: kafka
subtopic: "Nâng cao"
level: advanced
readTimeMin: 31
tags: [kafka, outbox, cdc, debezium, kafka-connect, postgresql, dual-write]
updatedAt: 2026-11-13
relatedQuestions: [q-kafka-28, q-kafka-36]
relatedArticles: [kafka-exactly-once, kafka-event-design-schema, kafka-real-world-problems, kafka-production-incidents, system-design-saga-outbox, elasticsearch-sync-database, kafka-connect-basics]
---

Gần như mọi service phát sự kiện đều bắt đầu bằng hai dòng: lưu vào database, rồi gửi lên Kafka. Hai dòng đó là hai hệ thống, không có transaction chung, và sớm hay muộn sẽ có lúc dòng thứ nhất thành công còn dòng thứ hai thì không (hoặc ngược lại). Transactional outbox giải quyết bằng cách biến "gửi sự kiện" thành "ghi một dòng" trong cùng transaction database, rồi để một tiến trình khác chuyển dòng đó lên Kafka. Bài này đi từ vấn đề dual write, qua hai cách chuyển (polling và CDC với Debezium), tới những sự cố vận hành mà CDC mang theo, đặc biệt là replication slot làm đầy đĩa database.

## 1. Tổng quan: outbox và CDC là gì và tại sao cần

Mục này trả lời: dual write sai ở đâu, outbox sửa bằng cách nào, và CDC thêm gì so với một job đọc bảng định kỳ.

### 1.1 Vấn đề cần giải quyết

`order-service` của **ShopNow** lưu đơn vào PostgreSQL rồi gửi `OrderPlaced`. Qua một năm, đối soát cho thấy:

- 0,02% đơn có trong database nhưng không có sự kiện: Kafka chậm đúng lúc, hoặc pod bị kill giữa hai bước. Các đơn đó không được trừ kho, không có email.
- Một số sự kiện có mà đơn không có: gửi sự kiện trước, sau đó transaction database rollback do vi phạm ràng buộc.
- Đội tìm kiếm cần đồng bộ bảng `products` (do một hệ thống cũ cập nhật trực tiếp bằng SQL, không phát sự kiện) sang Elasticsearch gần thời gian thực.

Đây là phần Kafka của bài toán được nêu ở mức kiến trúc trong [Saga và outbox](system-design-saga-outbox).

### 1.2 Outbox và CDC là gì

**Transactional outbox**: trong **cùng transaction** với thay đổi nghiệp vụ, service ghi sự kiện vào một bảng `outbox`. Transaction commit thì cả đơn lẫn sự kiện cùng tồn tại; rollback thì không cái nào. Một **relay** riêng đọc bảng outbox và gửi lên Kafka, thử lại tới khi thành công.

**Change Data Capture (CDC)**: đọc **nhật ký thay đổi** của database (WAL của PostgreSQL, binlog của MySQL) để biết mọi INSERT, UPDATE, DELETE đã commit, theo đúng thứ tự commit, rồi phát thành sự kiện. **Debezium** là bộ connector CDC mã nguồn mở chạy trên **Kafka Connect**.

Kết hợp: relay của outbox chính là Debezium đọc WAL, chỉ quan tâm bảng `outbox`, và dùng **outbox event router** để biến mỗi dòng thành một sự kiện đúng topic, đúng key.

Hình dung kế toán ghi sổ. Thay vì vừa ghi sổ vừa gọi điện báo các phòng ban (và đôi khi quên gọi, hoặc gọi rồi mới phát hiện ghi sai), kế toán ghi thêm một dòng "cần thông báo" vào chính cuốn sổ đó. Một nhân viên khác đọc sổ theo thứ tự và gọi điện cho từng dòng; nếu điện thoại bận thì gọi lại sau. Sổ là nguồn sự thật duy nhất.

### 1.3 Dùng để làm gì

- **Phát sự kiện nghiệp vụ không mất, không thừa** so với database.
- **Đồng bộ dữ liệu** từ database sang hệ thống khác (tìm kiếm, kho dữ liệu, cache) kể cả khi ứng dụng ghi không phát sự kiện.
- **Tách dần monolith**: đọc thay đổi của database cũ để cấp dữ liệu cho service mới.
- **Saga dựa trên sự kiện**: mỗi bước cập nhật trạng thái và phát sự kiện kế tiếp nguyên tử.

### 1.4 Khi nào dùng và khi nào không

Dùng outbox khi sự kiện **phải** khớp với database (đơn hàng, thanh toán, tồn kho). Dùng CDC trên bảng nghiệp vụ khi không sửa được ứng dụng ghi, hoặc cần bản sao dữ liệu hơn là sự kiện nghiệp vụ. Không cần khi sự kiện mất vài cái cũng không sao (gửi trực tiếp kèm callback), hoặc khi service không có database (dùng transaction Kafka). CDC mang theo một hệ thống phải vận hành (Kafka Connect, Debezium, replication slot); với lưu lượng nhỏ, polling publisher đơn giản hơn nhiều.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Exactly-once](kafka-exactly-once), [Saga và outbox](system-design-saga-outbox).

- **Mục 2**: thuật ngữ.
- **Mục 3**: các kiểu sai của dual write; transactional outbox; polling publisher; logical decoding và replication slot; Debezium trên Kafka Connect; snapshot; outbox event router; đảm bảo giao nhận và thứ tự.
- **Mục 4**: bảng outbox và code Spring, polling với `SKIP LOCKED`, cấu hình Debezium, chuẩn bị PostgreSQL, consumer chống trùng, giám sát slot, CDC bảng nghiệp vụ, runbook failover.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành production.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Dual write** | Ghi vào hai hệ thống không có transaction chung | Lưu đơn rồi gửi Kafka |
| **Outbox** | Bảng sự kiện ghi cùng transaction nghiệp vụ | `outbox_events` |
| **Relay** | Tiến trình chuyển outbox lên Kafka | Polling job, Debezium |
| **WAL** | Write-ahead log của PostgreSQL | Mọi thay đổi đã ghi |
| **Logical decoding** | Giải mã WAL thành thay đổi theo dòng | Plugin `pgoutput` |
| **Replication slot** | Con trỏ trên WAL; PostgreSQL giữ WAL tới vị trí slot đã xác nhận | `debezium_orders` |
| **Publication** | Tập bảng mà logical replication phát ra | `dbz_publication` |
| **LSN** | Log sequence number: vị trí trong WAL | `0/1A2B3C4D` |
| **Kafka Connect** | Khung chạy connector đọc/ghi Kafka | Cluster Connect 3 worker |
| **Snapshot** | Lần đọc toàn bộ dữ liệu bảng ban đầu | `snapshot.mode=initial` |
| **Outbox event router** | SMT của Debezium biến dòng outbox thành sự kiện | `io.debezium.transforms.outbox.EventRouter` |

**Mô hình tư duy:** database là **nguồn sự thật duy nhất**; Kafka là bản sao có thứ tự của một phần thay đổi trong database. Mọi lỗi của relay (chết, chậm, khởi động lại) chỉ có thể làm sự kiện tới **muộn** hoặc tới **hai lần**, không bao giờ làm sự kiện **không khớp** với database. Đổi lại, consumer phải chống trùng.

## 3. Cơ chế hoạt động

Mục này đi từ cách dual write hỏng, qua outbox, tới cách Debezium đọc WAL và những gì làm nó gửi lặp hay giữ WAL.

### 3.1 Dual write hỏng theo những cách nào

| Thứ tự | Sự cố giữa hai bước | Kết quả |
|---|---|---|
| Commit database rồi gửi Kafka | Pod chết, Kafka lỗi sau `delivery.timeout.ms` | Đơn có, sự kiện không |
| Gửi Kafka rồi commit database (cùng `@Transactional`) | Commit database thất bại (ràng buộc, timeout, failover) | Sự kiện có, đơn không |
| Gửi Kafka sau commit bằng `AFTER_COMMIT` listener | Pod chết sau commit, trước khi gửi xong | Đơn có, sự kiện không |
| Transaction Kafka + transaction database lồng nhau | Chết giữa hai lần commit | Một bên commit, bên kia không |

Không có thứ tự nào đúng trong mọi trường hợp, vì không có cơ chế commit hai pha giữa PostgreSQL và Kafka trong ứng dụng thông thường. Xác suất mỗi lần thấp, nhưng nhân với hàng triệu đơn mỗi tháng thì thành hàng trăm đơn lệch.

### 3.2 Transactional outbox

1. Service mở transaction database.
2. Ghi thay đổi nghiệp vụ (`INSERT INTO orders ...`).
3. Ghi sự kiện vào `outbox` (id sự kiện, loại aggregate, id aggregate, loại sự kiện, payload JSON, thời điểm).
4. Commit. Từ đây sự kiện "đã xảy ra" theo nghĩa của database.
5. Relay đọc các dòng outbox **đã commit**, theo thứ tự, gửi lên Kafka với key = id aggregate.
6. Gửi thành công (có ack): relay đánh dấu dòng đã phát (xoá, cập nhật cờ, hoặc lưu vị trí đã đọc).
7. Relay chết giữa bước 5 và 6: lần sau gửi lại, nên sự kiện có thể **trùng**; mang cùng `eventId` để consumer loại trùng.

Hệ quả thực tế: outbox chuyển vấn đề "mất hoặc thừa" thành "có thể trùng và có độ trễ". Cả hai đều xử lý được: trùng bằng consumer idempotent, độ trễ bằng relay đủ nhanh.

### 3.3 Polling publisher

Cách relay đơn giản nhất: một job đọc bảng outbox định kỳ.

```sql
SELECT id, aggregate_id, event_type, payload
  FROM outbox_events
 WHERE published_at IS NULL
 ORDER BY id
 LIMIT 200
 FOR UPDATE SKIP LOCKED;
```

`FOR UPDATE SKIP LOCKED` cho phép nhiều instance relay chạy song song mà không lấy trùng dòng. Sau khi gửi xong, đánh dấu `published_at` (hoặc xoá dòng) trong cùng transaction đã khoá.

Hai giới hạn:

- **Độ trễ và tải**: chu kỳ poll quyết định độ trễ; poll dày tạo tải liên tục lên database.
- **Thứ tự và khoảng trống**: id từ sequence được cấp **lúc INSERT**, không phải lúc commit. Transaction A lấy id 100, transaction B lấy id 101; B commit trước. Relay đọc "id > 99" thấy 101 (100 chưa commit nên không thấy); nếu relay lưu con trỏ "đã tới 101", dòng 100 commit sau sẽ bị **bỏ qua vĩnh viễn**. Vì vậy polling phải dựa trên cờ chưa phát (như câu lệnh trên), không dựa trên con trỏ id. Ngay cả vậy, thứ tự phát có thể khác thứ tự commit; sự kiện cùng aggregate thường không bị ảnh hưởng (cùng aggregate hiếm khi có hai transaction đồng thời nhờ khoá dòng hoặc optimistic locking), nhưng cần guard phiên bản ở consumer cho chắc.

### 3.4 Logical decoding và replication slot

CDC trên PostgreSQL dựa vào logical replication:

1. `wal_level=logical`: PostgreSQL ghi đủ thông tin vào WAL để giải mã thành thay đổi theo dòng.
2. **Publication** xác định bảng nào được phát (`CREATE PUBLICATION dbz_publication FOR TABLE outbox_events`).
3. **Replication slot** logical (`pgoutput`) là con trỏ bền vững trên WAL. Client kết nối bằng giao thức replication, nhận luồng thay đổi **đã commit**, theo **thứ tự commit**, mỗi thay đổi kèm LSN.
4. Client định kỳ **xác nhận** LSN đã xử lý xong (confirmed flush LSN). PostgreSQL **giữ lại mọi WAL** sau vị trí đó cho slot, kể cả khi WAL không còn cần cho việc gì khác.
5. Client mất kết nối: slot vẫn tồn tại, WAL tiếp tục bị giữ. Khi client quay lại, nó nhận tiếp từ confirmed flush LSN.

Hệ quả thực tế: slot là cam kết "tôi sẽ quay lại đọc". Connector dừng hai ngày nghĩa là PostgreSQL giữ hai ngày WAL trên đĩa của primary. Với database ghi nhiều, đó có thể là hàng trăm GB và làm đầy đĩa primary (mục 5.1). Từ PostgreSQL 13, `max_slot_wal_keep_size` giới hạn lượng WAL slot được giữ; vượt thì slot bị **vô hiệu hoá** (đổi lại: connector phải snapshot lại, có thể mất sự kiện).

### 3.5 Debezium trên Kafka Connect

Kafka Connect chạy connector trên một cụm worker; connector Debezium PostgreSQL là một **source connector** với một task:

1. Khi khởi động lần đầu, connector tạo (hoặc dùng) slot và publication, chạy **snapshot** theo `snapshot.mode` (mục 3.6).
2. Sau snapshot, connector đọc luồng thay đổi từ slot: mỗi INSERT/UPDATE/DELETE thành một record có cấu trúc `before`, `after`, `source` (LSN, transaction id, bảng, thời điểm), `op` (`c`, `u`, `d`, `r` cho snapshot).
3. Record đi qua chuỗi **SMT** (single message transform) như outbox event router, rồi converter (JSON, Avro), rồi được producer của Connect ghi lên Kafka.
4. Connect định kỳ (`offset.flush.interval.ms`, mặc định 60 giây) lưu **offset của connector** (LSN đã gửi lên Kafka thành công) vào topic `connect-offsets`.
5. Debezium xác nhận LSN với PostgreSQL theo offset đã lưu, để slot tiến lên và WAL được giải phóng.
6. Connector khởi động lại (deploy, rebalance của Connect, lỗi): đọc offset cuối đã lưu, yêu cầu slot phát lại từ đó. Mọi thay đổi sau offset cuối đã lưu nhưng đã gửi lên Kafka sẽ được **gửi lại**.

```flow
title: Ghi đơn và outbox trong một transaction, Debezium đọc WAL và phát sự kiện
actors: order-service, PostgreSQL, Debezium, order-events
order-service -> PostgreSQL: BEGIN; INSERT orders; INSERT outbox_events(OrderPlaced); COMMIT | Một transaction: không thể có đơn mà thiếu sự kiện.
PostgreSQL -> PostgreSQL: ghi WAL, commit tại LSN 0/5A10 | Slot giữ WAL từ LSN đã xác nhận trước đó.
Debezium -> PostgreSQL: đọc luồng logical replication từ slot debezium_orders
PostgreSQL --> Debezium: INSERT outbox_events tại LSN 0/5A10 | Chỉ thay đổi đã commit, theo thứ tự commit; bảng orders không trong publication.
Debezium -> Debezium: outbox event router: topic order-events, key = aggregate_id, header id = event id
Debezium -> order-events: ghi sự kiện, acks=all
order-events --> Debezium: ack
Debezium -> Debezium: lưu offset LSN 0/5A10 vào connect-offsets (mỗi 60 giây)
Debezium -> PostgreSQL: xác nhận flush LSN 0/5A10 | PostgreSQL được phép giải phóng WAL trước vị trí này.
note order-service: order-service không gọi Kafka: Kafka chậm hay sự cố không làm API đặt hàng lỗi
```

### 3.6 Snapshot

Bảng đã có dữ liệu trước khi connector chạy cần một lần đọc ban đầu. `snapshot.mode`:

- `initial` (mặc định): snapshot một lần khi chưa có offset, rồi chuyển sang luồng thay đổi.
- `no_data` (tên cũ `never`): không đọc dữ liệu cũ, chỉ luồng thay đổi từ lúc tạo slot. Hợp với outbox (dòng cũ đã được phát bằng cách khác hoặc không cần).
- `when_needed`: snapshot lại nếu offset không còn hợp lệ (slot mất).
- `initial_only`, `always`: các biến thể ít dùng.

Snapshot đọc bảng bằng một transaction nhất quán và phát record `op = r`. Với bảng lớn, snapshot ban đầu mất nhiều giờ và tạo lưu lượng lớn lên Kafka; **incremental snapshot** (gửi tín hiệu qua bảng `debezium_signal`) đọc theo từng khối, xen kẽ với luồng thay đổi, có thể dừng và tiếp tục.

Hệ quả thực tế: một snapshot lại ngoài ý muốn (do slot bị xoá, offset bị mất) phát lại toàn bộ bảng; với CDC bảng nghiệp vụ, consumer nhận hàng triệu bản ghi "đọc" và phải chịu được.

### 3.7 Outbox event router

SMT `io.debezium.transforms.outbox.EventRouter` biến dòng INSERT của bảng outbox thành sự kiện nghiệp vụ:

1. Chỉ xử lý INSERT; mặc định bỏ qua UPDATE và DELETE của bảng outbox (nên có thể xoá dòng ngay sau khi chèn, kể cả trong cùng transaction, mà sự kiện vẫn được phát vì WAL đã có INSERT).
2. **Topic**: theo cột `aggregatetype` (cấu hình `route.by.field`), mặc định thành `outbox.event.<aggregatetype>`; đổi bằng `route.topic.replacement`.
3. **Key**: cột `aggregateid` (cấu hình `table.field.event.key`): giữ thứ tự theo aggregate.
4. **Value**: cột `payload` (JSON), có thể mở rộng thành cấu trúc với `table.expand.json.payload`.
5. **Header**: id sự kiện (cột `id`) đưa vào header `id`; có thể đưa thêm cột khác vào header (`table.fields.additional.placement`).

Kết quả: consumer thấy một sự kiện nghiệp vụ sạch, không thấy cấu trúc `before/after` của CDC.

### 3.8 Đảm bảo giao nhận và thứ tự

- **At-least-once**: offset connector lưu theo chu kỳ, nên khởi động lại có thể gửi lại tới một chu kỳ dữ liệu (mặc định 60 giây) hoặc hơn. Kafka Connect từ 3.3 có exactly-once cho source connector (KIP-618) với những connector hỗ trợ; kiểm tra tài liệu Debezium của phiên bản bạn dùng trước khi dựa vào nó. Thiết kế mặc định vẫn là consumer chống trùng theo `eventId`.
- **Thứ tự**: WAL theo thứ tự commit; một task duy nhất; key = id aggregate nên cùng aggregate cùng partition. Thứ tự theo aggregate được giữ từ commit tới consumer.

```flow
title: Connector khởi động lại từ offset cũ, phát lặp, consumer bỏ bản trùng
actors: Debezium, order-events, connect-offsets, inventory-service
Debezium -> order-events: phát sự kiện LSN 0/5A10 đến 0/5F80 (1.200 sự kiện)
Debezium -> connect-offsets: lần lưu offset gần nhất: LSN 0/5A00 | Lần lưu kế tiếp đến sau 60 giây.
Debezium -x Debezium: worker Connect bị khởi động lại khi deploy
Debezium -> connect-offsets: đọc offset cuối: 0/5A00
Debezium -> order-events: phát lại từ 0/5A00: 1.200 sự kiện lần hai | Cùng event id trong header, cùng key.
inventory-service -> order-events: đọc sự kiện ORD-901 lần hai
inventory-service -> inventory-service: INSERT processed_events(event_id) xung đột: bỏ qua | Cùng transaction với trừ kho: không trừ hai lần.
note inventory-service: không có khoá chống trùng: tồn kho bị trừ hai lần cho 1.200 đơn
```

## 4. Sử dụng trong thực tế

### 4.1 Bảng outbox và code Spring

```sql
CREATE TABLE outbox_events (
  id             uuid PRIMARY KEY,
  aggregatetype  varchar(64)  NOT NULL,   -- 'order' → topic order-events
  aggregateid    varchar(64)  NOT NULL,   -- key Kafka
  type           varchar(64)  NOT NULL,   -- OrderPlaced, OrderPaid...
  payload        jsonb        NOT NULL,
  created_at     timestamptz  NOT NULL DEFAULT now()
);
```

```java
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
class Outbox {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    Outbox(JdbcClient jdbc, ObjectMapper json) { this.jdbc = jdbc; this.json = json; }

    @Transactional(propagation = Propagation.MANDATORY)      // bắt buộc nằm trong transaction nghiệp vụ
    void add(String aggregateType, String aggregateId, String type, Object payload) {
        try {
            jdbc.sql("""
                INSERT INTO outbox_events (id, aggregatetype, aggregateid, type, payload)
                VALUES (:id, :at, :aid, :type, CAST(:payload AS jsonb))""")
              .param("id", UUID.randomUUID()).param("at", aggregateType)
              .param("aid", aggregateId).param("type", type)
              .param("payload", json.writeValueAsString(payload))
              .update();
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Không serialize được sự kiện " + type, e);
        }
    }
}

@Service
class PlaceOrderService {
    private final OrderRepository orders;
    private final Outbox outbox;

    PlaceOrderService(OrderRepository orders, Outbox outbox) { this.orders = orders; this.outbox = outbox; }

    @Transactional
    public Order place(PlaceOrderCommand cmd) {
        Order order = orders.save(Order.from(cmd));
        outbox.add("order", order.id(), "OrderPlaced", OrderPlacedPayload.from(order));
        return order;
    }
}
```

Điểm quyết định:

- `Propagation.MANDATORY`: gọi `outbox.add` ngoài transaction là lỗi ngay, không âm thầm ghi riêng.
- Payload là integration event được thiết kế (bài [Thiết kế sự kiện](kafka-event-design-schema)), không phải entity.
- `id` (UUID) sinh ở đây là `eventId` mà consumer dùng chống trùng; mọi lần gửi lại mang cùng id.

### 4.2 Polling publisher khi chưa có CDC

`coupon-service` có lưu lượng nhỏ (vài chục sự kiện/phút); đội chọn polling thay vì vận hành Debezium:

```java
import java.util.List;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

@Component
class OutboxPoller {
    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;

    OutboxPoller(JdbcClient jdbc, KafkaTemplate<String, String> kafka) { this.jdbc = jdbc; this.kafka = kafka; }

    @Scheduled(fixedDelay = 500)
    @Transactional
    public void publishBatch() {
        List<OutboxRow> rows = jdbc.sql("""
                SELECT id, aggregatetype, aggregateid, type, payload::text AS payload
                  FROM outbox_events ORDER BY created_at LIMIT 200
                   FOR UPDATE SKIP LOCKED""")
            .query(OutboxRow.class).list();
        if (rows.isEmpty()) return;

        var futures = rows.stream().map(r -> {
            var rec = new org.apache.kafka.clients.producer.ProducerRecord<>(
                r.aggregatetype() + "-events", r.aggregateid(), r.payload());
            rec.headers().add("id", r.id().toString().getBytes());
            rec.headers().add("eventType", r.type().getBytes());
            return kafka.send(rec);
        }).toList();
        futures.forEach(java.util.concurrent.CompletableFuture::join);   // mọi record phải có ack

        jdbc.sql("DELETE FROM outbox_events WHERE id IN (:ids)")
            .param("ids", rows.stream().map(OutboxRow::id).toList()).update();
    }
}
```

Điểm quyết định:

- Chọn theo dòng **còn trong bảng** (xoá sau khi phát), không theo con trỏ id: không bỏ sót dòng commit muộn (mục 3.3).
- Chờ **mọi** future có ack rồi mới xoá; một record lỗi thì `join` ném ngoại lệ, transaction rollback, cả lô được thử lại ở chu kỳ sau (có thể trùng: consumer chống trùng).
- `SKIP LOCKED` cho phép nhiều pod chạy job; với yêu cầu thứ tự chặt theo aggregate, chỉ để **một** pod chạy (khoá ShedLock), vì hai pod có thể phát hai sự kiện của cùng aggregate theo thứ tự đảo.
- Bảng xoá liên tục cần autovacuum đủ mạnh; theo dõi bloat của bảng outbox.

### 4.3 Debezium với outbox event router

Đăng ký connector qua REST API của Kafka Connect:

```json
{
  "name": "order-outbox",
  "config": {
    "connector.class": "io.debezium.connector.postgresql.PostgresConnector",
    "tasks.max": "1",
    "database.hostname": "orders-db.shopnow.internal",
    "database.port": "5432",
    "database.user": "debezium",
    "database.password": "${secrets:orders-db/debezium-password}",
    "database.dbname": "orders",
    "topic.prefix": "orders-db",
    "plugin.name": "pgoutput",
    "slot.name": "debezium_order_outbox",
    "publication.name": "dbz_order_outbox",
    "publication.autocreate.mode": "disabled",
    "table.include.list": "public.outbox_events",
    "snapshot.mode": "no_data",
    "heartbeat.interval.ms": "10000",
    "transforms": "outbox",
    "transforms.outbox.type": "io.debezium.transforms.outbox.EventRouter",
    "transforms.outbox.route.by.field": "aggregatetype",
    "transforms.outbox.route.topic.replacement": "${routedByValue}-events",
    "transforms.outbox.table.field.event.key": "aggregateid",
    "transforms.outbox.table.fields.additional.placement": "type:header:eventType",
    "transforms.outbox.table.expand.json.payload": "true",
    "key.converter": "org.apache.kafka.connect.storage.StringConverter",
    "value.converter": "org.apache.kafka.connect.json.JsonConverter",
    "value.converter.schemas.enable": "false",
    "producer.override.acks": "all",
    "producer.override.enable.idempotence": "true"
  }
}
```

Điểm quyết định:

- `tasks.max: 1`: connector PostgreSQL chỉ dùng một task; thứ tự toàn cục theo commit.
- `snapshot.mode: no_data`: bảng outbox không cần dữ liệu cũ.
- `publication.autocreate.mode: disabled` và publication tạo sẵn chỉ gồm bảng outbox: user Debezium không cần quyền tạo publication, và không phát nhầm bảng khác.
- `route.topic.replacement: ${routedByValue}-events`: `aggregatetype = order` thành topic `order-events`.
- `heartbeat.interval.ms`: gửi nhịp đều đặn để offset tiến lên ngay cả khi bảng outbox lâu không có ghi (mục 4.6).
- Mật khẩu lấy qua config provider, không viết thẳng vào JSON.

### 4.4 Chuẩn bị PostgreSQL

```sql
-- postgresql.conf (cần khởi động lại): wal_level = logical; max_replication_slots = 10; max_wal_senders = 10
-- Giới hạn WAL slot được giữ (PostgreSQL 13+): max_slot_wal_keep_size = '50GB'

CREATE ROLE debezium WITH LOGIN REPLICATION PASSWORD '...';
GRANT CONNECT ON DATABASE orders TO debezium;
GRANT USAGE ON SCHEMA public TO debezium;
GRANT SELECT ON public.outbox_events TO debezium;

CREATE PUBLICATION dbz_order_outbox FOR TABLE public.outbox_events;
```

Điểm quyết định:

- `max_slot_wal_keep_size = 50GB`: chọn nhỏ hơn hẳn dung lượng trống của đĩa WAL; khi connector dừng quá lâu, slot bị vô hiệu hoá thay vì làm đầy đĩa primary. Đánh đổi có ý thức: mất slot nghĩa là phải dựng lại connector và có thể bỏ sót sự kiện (với outbox, các dòng chưa xoá vẫn còn trong bảng nên có thể phát bù bằng polling).
- Quyền tối thiểu: `REPLICATION` và `SELECT` trên bảng cần đọc.
- Trên dịch vụ quản lý (RDS, Cloud SQL) bật logical replication bằng tham số của dịch vụ (`rds.logical_replication`) thay vì sửa file.

### 4.5 Consumer chống trùng theo id sự kiện

```java
@KafkaListener(topics = "order-events", groupId = "inventory")
@Transactional
void on(ConsumerRecord<String, String> record) {
    String eventId = new String(record.headers().lastHeader("id").value());
    int fresh = jdbc.sql("INSERT INTO processed_events(consumer, event_id) VALUES ('inventory', :id) ON CONFLICT DO NOTHING")
                    .param("id", eventId).update();
    if (fresh == 0) return;                                   // bản phát lặp từ connector
    reserveStock(parse(record.value()));
}
```

Debezium outbox event router đặt id sự kiện vào header `id` dưới dạng chuỗi khi dùng `StringConverter` cho header (hoặc theo converter của header); kiểm tra định dạng thực tế bằng console consumer với `--property print.headers=true` trước khi viết parser.

### 4.6 Giám sát replication slot

Truy vấn chạy mỗi phút, xuất làm metric:

```sql
SELECT slot_name,
       active,
       pg_size_pretty(pg_wal_lsn_diff(pg_current_wal_lsn(), confirmed_flush_lsn)) AS retained_wal,
       wal_status,                      -- reserved | extended | unreserved | lost (PG13+)
       safe_wal_size
  FROM pg_replication_slots
 WHERE slot_type = 'logical';
```

Ngưỡng ShopNow: `retained_wal` > 5 GB cảnh báo, > 20 GB trang trực; `active = false` quá 5 phút cảnh báo; `wal_status = 'unreserved'` trang trực (sắp mất slot). Phía Debezium: metric `MilliSecondsBehindSource` và `MilliSecondsSinceLastEvent` (JMX), trạng thái task qua `GET /connectors/order-outbox/status`.

Vấn đề kinh điển với database ít ghi: nếu bảng trong publication không có thay đổi nhưng các database khác trên cùng server sinh WAL, slot không tiến (không có sự kiện nào để xác nhận) và WAL tích tụ. `heartbeat.interval.ms` kèm `heartbeat.action.query` (ví dụ cập nhật một bảng `debezium_heartbeat` nằm trong publication) tạo thay đổi định kỳ để offset và slot tiến lên.

### 4.7 CDC bảng nghiệp vụ cho tìm kiếm

Bảng `products` do hệ thống cũ cập nhật bằng SQL trực tiếp. Đội tìm kiếm dùng Debezium đọc thẳng bảng (không outbox), connector Elasticsearch phía sau ghi vào index:

- Sự kiện là **hình ảnh dòng** (`before`/`after`), không phải sự kiện nghiệp vụ: phù hợp đồng bộ dữ liệu, không phù hợp làm hợp đồng cho nhiều đội (đổi cột là đổi hợp đồng).
- `snapshot.mode: initial` để nạp toàn bộ sản phẩm lần đầu; bảng 8 triệu dòng mất khoảng 2 giờ; dùng incremental snapshot để không chặn luồng thay đổi.
- Topic CDC đặt `cleanup.policy=compact` theo khoá chính: luôn có trạng thái mới nhất của mỗi sản phẩm, dựng lại index bằng cách đọc từ đầu.
- DELETE tạo record `op = d` và (mặc định) một tombstone để compaction xoá khoá.
- Thêm cột vào bảng: Debezium phát record có thêm field; consumer tolerant reader không bị ảnh hưởng. Đổi tên hay xoá cột: phá consumer, cần phối hợp như thay đổi schema (bài [Thiết kế sự kiện](kafka-event-design-schema)).

### 4.8 Runbook khi PostgreSQL failover

Trước PostgreSQL 17, replication slot logical **không** được sao chép sang standby. Sau khi failover, primary mới không có slot `debezium_order_outbox`:

1. Connector lỗi `replication slot "debezium_order_outbox" does not exist` (hoặc tự tạo slot mới tuỳ cấu hình, bắt đầu từ vị trí hiện tại, **bỏ sót** thay đổi giữa offset cuối và lúc failover).
2. Với outbox: các dòng outbox chưa xoá (nếu relay xoá sau khi phát) hoặc theo thời gian `created_at` sau offset cuối có thể được phát bù bằng một job polling một lần; consumer chống trùng xử lý phần chồng lấn.
3. Với CDC bảng nghiệp vụ: chạy incremental snapshot cho các bảng bị ảnh hưởng.
4. Ghi nhận thời điểm failover và LSN cuối của connector để giới hạn phạm vi phát bù.

PostgreSQL 17 hỗ trợ slot đồng bộ sang standby (failover slot) khi tạo slot với tuỳ chọn failover và cấu hình `sync_replication_slots`; Debezium có tuỳ chọn tương ứng ở các bản mới. Dịch vụ quản lý có thể có cơ chế riêng. Kiểm tra trên staging bằng một lần failover thật trước khi tin vào nó.

### 4.9 Job đối soát giữa database và topic

Outbox loại bỏ dual write trong code, nhưng lỗi vận hành (slot mất khi failover, connector dừng quá `max_slot_wal_keep_size`, ai đó xoá nhầm dòng outbox) vẫn có thể làm thiếu sự kiện. Cách duy nhất biết chắc là đối soát. ShopNow chạy mỗi đêm cho ngày hôm trước:

1. Một consumer riêng (group `reconcile-orders-YYYYMMDD`) dùng `offsetsForTimes` để seek tới đầu ngày trên mọi partition của `order-events`, đọc tới cuối ngày (cộng 10 phút dư cho độ trễ), ghi `(orderId, eventType)` của mọi `OrderPlaced` vào bảng tạm `reconcile_seen`.
2. Truy vấn tìm đơn thiếu:

```sql
SELECT o.id
  FROM orders o
 WHERE o.created_at >= :dayStart AND o.created_at < :dayEnd
   AND NOT EXISTS (SELECT 1 FROM reconcile_seen s
                    WHERE s.order_id = o.id AND s.event_type = 'OrderPlaced');
```

3. Đơn thiếu được ghi lại vào outbox với **cùng `eventId` nếu còn biết** (đọc từ bảng lưu vết) hoặc id mới kèm cờ `reconciled = true` trong payload; relay phát như bình thường, consumer chống trùng xử lý trường hợp sự kiện thật ra chỉ tới muộn.
4. Số đơn thiếu được xuất thành metric; khác 0 là phiếu điều tra, lớn hơn 100 là trang trực.

Điểm quyết định:

- Đọc theo **thời gian sự kiện** bằng `offsetsForTimes`, không quét toàn topic.
- Cửa sổ dư 10 phút ở cuối ngày tránh báo động giả cho đơn tạo lúc 23:59:59 mà sự kiện tới lúc 00:00:01.
- Đối soát theo chiều ngược lại (sự kiện có mà đơn không) cũng chạy, vì đó là dấu hiệu ai đó gửi trực tiếp lên topic, bỏ qua outbox.

Kiểm chứng job: trên staging, xoá có chủ đích 5 dòng outbox trước khi Debezium kịp đọc (dừng connector, xoá, chạy lại) và khẳng định job đêm đó tìm ra đúng 5 đơn.

## 5. Bẫy thường gặp và sự cố

### 5.1 Replication slot làm đầy đĩa primary

- **Triệu chứng:** đĩa của primary `orders-db` tăng đều 20 GB mỗi giờ; cảnh báo đĩa lúc 3 giờ sáng; nếu đầy, PostgreSQL ngừng ghi và toàn bộ việc đặt hàng dừng.
- **Nguyên nhân gốc:** connector Debezium dừng từ chiều hôm trước (lỗi cấu hình sau deploy Connect); slot `active = false`, WAL bị giữ.
- **Khắc phục ngay:** khôi phục connector nếu nhanh; nếu không kịp, **xoá slot** (`SELECT pg_drop_replication_slot('debezium_order_outbox')`) để giải phóng WAL, chấp nhận dựng lại connector và phát bù.
- **Phòng ngừa:** `max_slot_wal_keep_size`; cảnh báo theo `retained_wal` và `active`; Connect có giám sát trạng thái task; heartbeat cho database ít ghi.

### 5.2 Dual write "đã có callback" vẫn mất sự kiện

- **Triệu chứng:** đối soát thấy 0,02% đơn không có sự kiện, dù producer có callback log lỗi.
- **Nguyên nhân gốc:** pod bị kill sau commit database, trước khi record rời bộ đệm producer; callback không bao giờ chạy.
- **Khắc phục ngay:** job đối soát phát bù theo danh sách đơn thiếu.
- **Phòng ngừa:** outbox cho mọi sự kiện phải khớp database.

### 5.3 Polling theo con trỏ id bỏ sót sự kiện

- **Triệu chứng:** thỉnh thoảng một sự kiện trong outbox không bao giờ được phát; dòng vẫn nằm trong bảng với `published_at` null, id nhỏ hơn con trỏ đã lưu.
- **Nguyên nhân gốc:** relay đọc `WHERE id > :lastId`; transaction giữ id nhỏ commit sau transaction giữ id lớn.
- **Khắc phục ngay:** phát các dòng còn sót.
- **Phòng ngừa:** chọn theo trạng thái chưa phát (mục 4.2), không theo con trỏ; hoặc dùng CDC (đọc theo thứ tự commit).

### 5.4 Snapshot lại ngoài ý muốn

- **Triệu chứng:** topic `products-cdc` nhận 8 triệu record trong 2 giờ; consumer tìm kiếm lag lớn; một consumer khác (gửi thông báo "sản phẩm có hàng trở lại") gửi hàng loạt thông báo sai.
- **Nguyên nhân gốc:** topic `connect-offsets` bị xoá khi dọn môi trường (hoặc đổi tên connector); connector không thấy offset, chạy snapshot `initial`.
- **Khắc phục ngay:** dừng consumer có tác dụng phụ; cho consumer đồng bộ dữ liệu chạy hết.
- **Phòng ngừa:** bảo vệ `connect-offsets` (RF 3, không xoá); không đổi tên connector; consumer có tác dụng phụ bỏ qua record `op = r`.

### 5.5 Connector khởi động lại, sự kiện bị xử lý hai lần

- **Triệu chứng:** sau mỗi lần deploy Kafka Connect, một số đơn bị trừ kho hai lần.
- **Nguyên nhân gốc:** phát lại từ offset đã lưu cuối (tới 60 giây dữ liệu); consumer không chống trùng.
- **Khắc phục ngay:** điều chỉnh tồn kho theo nhật ký.
- **Phòng ngừa:** consumer chống trùng theo `eventId` trong cùng transaction (mục 4.5).

### 5.6 Failover database làm mất slot

- **Triệu chứng:** sau failover theo kế hoạch, connector báo slot không tồn tại hoặc tự tạo slot mới; các sự kiện trong vài phút quanh failover không bao giờ tới consumer.
- **Nguyên nhân gốc:** slot logical không có trên standby (trước PostgreSQL 17).
- **Khắc phục ngay:** phát bù theo runbook mục 4.8.
- **Phòng ngừa:** runbook failover có bước Debezium; dùng failover slot nếu nền tảng hỗ trợ; outbox giữ dòng thêm một thời gian (xoá bằng job sau 24 giờ thay vì ngay) để có nguồn phát bù.

:::pitfall Phát sự kiện CDC của bảng nghiệp vụ như hợp đồng công khai
Sự kiện CDC phản ánh cấu trúc bảng: đổi tên cột, tách bảng, đổi kiểu là thay đổi phá vỡ cho mọi consumer, và tên cột nội bộ trở thành API. Với sự kiện cho nhiều đội, dùng outbox với payload được thiết kế; CDC bảng nghiệp vụ để dành cho đồng bộ dữ liệu do một đội kiểm soát.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách phát | Khớp database | Độ trễ | Thứ tự | Vận hành | Dùng khi |
|---|---|---|---|---|---|
| Gửi trực tiếp + callback | Không | Thấp | Theo thứ tự gửi | Đơn giản | Sự kiện mất được |
| `AFTER_COMMIT` listener | Không có thừa, có thể thiếu | Thấp | Theo thứ tự gửi | Đơn giản | Thông báo không quan trọng |
| Outbox + polling | Có | Theo chu kỳ poll | Gần đúng; một relay thì tốt hơn | Thấp | Lưu lượng nhỏ, không có hạ tầng CDC |
| Outbox + Debezium | Có | Dưới giây | Theo thứ tự commit | Connect, slot, giám sát | Lưu lượng lớn, nhiều service |
| CDC bảng nghiệp vụ | Có (hình ảnh dòng) | Dưới giây | Theo thứ tự commit | Như trên | Đồng bộ dữ liệu, không sửa được ứng dụng |
| Event sourcing (log là nguồn) | Không có dual write | Thấp | Theo log | Thay đổi kiến trúc lớn | Miền cần lịch sử đầy đủ |

Không dùng outbox khi service không có database quan hệ cục bộ, hoặc khi nguồn sự thật đã là Kafka (event sourcing, Kafka Streams). Không dùng CDC khi đội không có năng lực vận hành Kafka Connect và replication slot; một polling publisher có giám sát tốt đáng tin hơn một connector không ai theo dõi.

## 7. Vận hành production

- **Kafka Connect**: cụm ít nhất 3 worker ở chế độ phân tán; topic `connect-configs`, `connect-offsets`, `connect-status` RF 3, compact, không bao giờ xoá; giám sát trạng thái connector và task (`FAILED` là trang trực với connector outbox).
- **Replication slot**: cảnh báo theo WAL bị giữ, `active`, `wal_status`; `max_slot_wal_keep_size` nhỏ hơn dung lượng trống; mỗi slot có chủ sở hữu, slot không dùng phải xoá.
- **Độ trễ đầu cuối**: đo từ `created_at` của dòng outbox tới lúc sự kiện có mặt trên topic (Debezium đặt thời điểm nguồn trong `source.ts_ms`); SLO ShopNow: p99 dưới 2 giây.
- **Đối soát**: job hằng ngày so số đơn trong database với số `OrderPlaced` trên topic (theo id), báo cáo chênh lệch; đây là cách duy nhất phát hiện mất sự kiện do lỗi vận hành.
- **Dọn bảng outbox**: xoá ngay (Debezium) hoặc sau một khoảng giữ để phát bù; theo dõi bloat và autovacuum của bảng.
- **Nâng cấp Debezium và PostgreSQL**: thử trên staging với failover thật; đọc ghi chú phiên bản về thay đổi tên cấu hình (`snapshot.mode` từng đổi tên giá trị).
- **Bảo mật**: user Debezium chỉ có quyền replication và đọc bảng cần; bí mật qua config provider; topic outbox có ACL như topic nghiệp vụ.

## 8. Góc phỏng vấn

:::interview "Lưu database rồi gửi Kafka bị dual write: outbox và CDC giải quyết thế nào?"
Database và Kafka không có transaction chung: commit rồi gửi thì có thể mất sự kiện (pod chết, Kafka lỗi), gửi rồi commit thì có thể có sự kiện cho dữ liệu bị rollback. Transactional outbox ghi sự kiện vào bảng outbox trong cùng transaction với thay đổi nghiệp vụ, nên hai thứ luôn khớp; một relay chuyển outbox lên Kafka và thử lại tới khi có ack. Relay có thể là polling (`FOR UPDATE SKIP LOCKED`, chọn theo dòng chưa phát chứ không theo con trỏ id) hoặc CDC: Debezium đọc WAL qua replication slot theo thứ tự commit, outbox event router chọn topic theo loại aggregate và key theo id aggregate. Relay là at-least-once nên consumer chống trùng theo `eventId` trong cùng transaction database.
:::

:::interview "Vận hành Debezium: snapshot, replication slot, đổi schema bảng, gửi lặp sau khi khởi động lại."
Replication slot giữ WAL tới vị trí connector xác nhận; connector dừng là WAL tích tụ trên primary và có thể làm đầy đĩa, nên cần cảnh báo theo WAL bị giữ, `max_slot_wal_keep_size`, heartbeat cho database ít ghi. Snapshot đọc dữ liệu ban đầu; mất offset hoặc slot có thể gây snapshot lại toàn bộ, nên bảo vệ `connect-offsets` và dùng incremental snapshot cho bảng lớn. Offset lưu theo chu kỳ (60 giây) nên khởi động lại phát lặp; consumer phải idempotent. Thêm cột an toàn, đổi hoặc xoá cột phá consumer của CDC bảng nghiệp vụ, đó là lý do sự kiện công khai đi qua outbox. Trước PostgreSQL 17, slot không theo sang standby khi failover: cần runbook phát bù.
:::

## Key takeaways

- Lưu database rồi gửi Kafka là dual write: không có thứ tự nào đúng trong mọi sự cố.
- Outbox ghi sự kiện cùng transaction nghiệp vụ; relay chuyển lên Kafka, at-least-once, consumer chống trùng theo `eventId`.
- Polling chọn theo dòng chưa phát, không theo con trỏ id; CDC đọc WAL theo thứ tự commit.
- Replication slot giữ WAL khi connector dừng: giám sát, giới hạn bằng `max_slot_wal_keep_size`, heartbeat cho database ít ghi.
- Sự kiện công khai đi qua outbox với payload thiết kế; CDC bảng nghiệp vụ để đồng bộ dữ liệu.
- Có runbook cho failover database và snapshot lại; đối soát hằng ngày giữa database và topic.
