---
id: art-kafka-exactly-once
slug: kafka-exactly-once
title: "Exactly-once trong Kafka: transaction, read_committed, zombie fencing"
summary: "Exactly-once của Kafka đảm bảo gì: idempotent producer, transaction coordinator và control marker, read_committed và LSO, consume-transform-produce, zombie fencing, EOS trong Spring Kafka và ranh giới của nó."
topic: kafka
subtopic: "Nâng cao"
level: advanced
readTimeMin: 29
tags: [kafka, exactly-once, transactions, idempotence, read-committed, zombie-fencing, spring-kafka]
updatedAt: 2026-11-13
relatedQuestions: [q-kafka-05, q-kafka-26]
relatedArticles: [kafka-producer-reliability, kafka-offset-commit, kafka-error-handling, kafka-outbox-cdc, kafka-real-world-problems, kafka-production-incidents, kafka-streams-basics]
---

"Kafka hỗ trợ exactly-once" là câu đúng, và cũng là câu gây hiểu lầm đắt giá nhất trong các cuộc thảo luận thiết kế. Exactly-once semantics (EOS) của Kafka là một cơ chế cụ thể: các lượt ghi vào nhiều partition cùng với việc commit offset của consumer được gói thành một đơn vị nguyên tử, và consumer đọc đúng cách sẽ không thấy phần bị huỷ. Nó **không** làm cho email chỉ được gửi một lần, hay dòng database chỉ được ghi một lần. Bài này mở cơ chế transaction ra từng bước, chỉ rõ ranh giới của nó, và cách ghép nó với consumer idempotent và outbox để có kết quả "đúng một lần" thật sự ở cấp nghiệp vụ.

## 1. Tổng quan: exactly-once là gì và tại sao cần

Mục này trả lời: "exactly-once" nghĩa là gì trong một hệ phân tán, Kafka đảm bảo đến đâu, và khi nào đáng trả giá cho nó.

### 1.1 Vấn đề cần giải quyết

`order-enricher` của **ShopNow** đọc `order-events`, gắn thêm thông tin khách hàng và khu vực giao hàng, rồi ghi sang `order-enriched`; `revenue-aggregator` đọc `order-enriched` để tính doanh thu theo giờ và ghi vào `revenue-hourly`. Trước khi bật transaction:

- Mỗi lần `order-enricher` bị khởi động lại giữa lô, vài trăm đơn xuất hiện hai lần trong `order-enriched`: đã ghi kết quả nhưng chưa kịp commit offset đầu vào.
- Doanh thu theo giờ lệch so với đối soát kế toán 0,3–0,8% mỗi ngày.
- Một lần mạng chập chờn, hai instance `order-enricher` cùng xử lý một partition trong vài chục giây (instance cũ treo GC rồi sống lại), cùng ghi kết quả.

### 1.2 Exactly-once là gì

Trong hệ phân tán, message có thể được **giao** nhiều lần (retry, khởi động lại); không ai tránh được điều đó. "Exactly-once" thực chất là **hiệu ứng đúng một lần** (effectively once): dù được giao nhiều lần, kết quả quan sát được giống như xử lý một lần.

Kafka đạt được điều đó **trong phạm vi Kafka** bằng ba mảnh:

1. **Idempotent producer**: retry nội bộ không tạo bản trùng (bài [Producer không mất message](kafka-producer-reliability)).
2. **Transaction**: ghi vào nhiều partition và commit offset consumer cùng thành công hoặc cùng huỷ; producer cũ "zombie" bị chặn.
3. **Consumer `read_committed`**: chỉ đọc dữ liệu của transaction đã commit.

Hình dung chuyển khoản trong một ngân hàng: trừ tài khoản A, cộng tài khoản B, đánh dấu lệnh đã xử lý, cả ba nằm trong một giao dịch sổ cái. Nhưng nếu lệnh còn kèm "gửi SMS cho khách", SMS nằm ngoài sổ cái; giao dịch có huỷ thì SMS cũng đã đi.

### 1.3 Dùng để làm gì

- **Pipeline Kafka → Kafka**: đọc, biến đổi, ghi (enrich, lọc, định tuyến) không trùng không mất.
- **Tổng hợp trạng thái** với Kafka Streams: đếm, tổng, join mà con số không lệch khi có sự cố.
- **Ghi nguyên tử nhiều topic**: một lệnh nghiệp vụ sinh nhiều sự kiện trên nhiều topic, consumer không bao giờ thấy "một nửa".

### 1.4 Khi nào đáng dùng và khi nào không

Đáng dùng khi đầu ra là Kafka, trùng lặp làm sai số liệu, và có thể chấp nhận vài chục tới vài trăm mili giây độ trễ thêm. Không cần khi consumer ghi ra một database duy nhất (consumer idempotent với khoá duy nhất rẻ và đơn giản hơn), khi xử lý trùng vô hại (log, metric), hoặc khi tác dụng phụ chính nằm ngoài Kafka (email, gọi API đối tác) vì transaction không bao được chúng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Producer không mất message](kafka-producer-reliability), [Xử lý lỗi consumer](kafka-error-handling).

- **Mục 2**: thuật ngữ.
- **Mục 3**: transaction coordinator và `transactional.id`; vòng đời một transaction; control marker và `read_committed`; consume-transform-produce; zombie fencing; EOS v2; ranh giới của EOS.
- **Mục 4**: Spring Kafka consume-transform-produce, transaction chỉ phía producer, cấu hình consumer, Kafka cộng database, Kafka Streams, xử lý transaction treo, kiểm thử, metric.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành production.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Mặc định / ví dụ |
|---|---|---|
| **`transactional.id`** | Định danh ổn định của producer transaction qua các lần khởi động | `order-enricher-tx-0` |
| **PID và epoch** | Producer ID và số thế hệ; epoch tăng mỗi lần `initTransactions` | PID 4021, epoch 7 |
| **Transaction coordinator** | Broker quản lý trạng thái transaction của một `transactional.id` | Leader partition `__transaction_state` tương ứng |
| **`__transaction_state`** | Topic nội bộ lưu trạng thái transaction | 50 partition, RF 3 |
| **Control marker** | Record đặc biệt COMMIT/ABORT ghi vào partition tham gia | Chiếm một offset, consumer không thấy |
| **LSO** (last stable offset) | Offset đầu tiên của transaction đang mở sớm nhất | Giới hạn đọc của `read_committed` |
| **`isolation.level`** | Consumer đọc gì | `read_uncommitted` (mặc định), `read_committed` |
| **`transaction.timeout.ms`** | Transaction mở quá lâu bị coordinator huỷ | 60.000 |
| **Zombie** | Instance cũ tưởng đã chết nhưng vẫn ghi | Pod treo GC rồi sống lại |
| **Fencing** | Chặn producer có epoch cũ | `ProducerFencedException` |
| **EOS v2** | Cơ chế fencing theo consumer group (KIP-447) | `exactly_once_v2` |

**Mô hình tư duy:** transaction Kafka **không** ngăn record được ghi; mọi record của transaction đều được ghi ngay vào log. Nó chỉ quyết định record đó **có được nhìn thấy** hay không, bằng một dấu COMMIT hoặc ABORT ghi sau. "Nguyên tử" nghĩa là: với consumer `read_committed`, hoặc thấy toàn bộ, hoặc không thấy gì. Consumer `read_uncommitted` vẫn thấy tất cả, kể cả phần bị huỷ.

## 3. Cơ chế hoạt động

Mục này theo một transaction từ lúc producer khởi tạo tới lúc consumer phía sau đọc được kết quả, rồi xét các trường hợp lỗi.

### 3.1 Transaction coordinator và `transactional.id`

Mỗi `transactional.id` được gán cho một partition của `__transaction_state` theo hash, và leader của partition đó là **transaction coordinator** của nó. Khi producer gọi `initTransactions()`:

1. Producer tìm coordinator (`FindCoordinator` loại TRANSACTION).
2. Gửi `InitProducerId(transactional.id)`. Coordinator tra trạng thái đã lưu:
   - Chưa từng thấy: cấp PID mới, epoch 0.
   - Đã có: giữ PID, **tăng epoch**. Nếu transaction trước của id này còn dở, coordinator **huỷ** nó (hoặc hoàn tất nếu đã ở bước chuẩn bị commit).
3. Từ đây, mọi request mang epoch nhỏ hơn đều bị broker từ chối: producer cũ cùng id bị **fence**.

Hệ quả thực tế: `transactional.id` là thứ cho phép Kafka nhận ra "đây là cùng một producer logic sau khi khởi động lại". Sinh id ngẫu nhiên mỗi lần khởi động thì không có fencing và transaction dở dang của lần trước không bị huỷ ngay (phải chờ hết `transaction.timeout.ms`).

### 3.2 Vòng đời một transaction

1. **`beginTransaction()`**: chỉ đánh dấu cục bộ, không gọi mạng.
2. **`send(...)`** tới một partition lần đầu trong transaction: producer báo coordinator thêm partition đó vào transaction (`AddPartitionsToTxn`), coordinator ghi vào `__transaction_state`. Record được ghi vào log partition như bình thường, có cờ "thuộc transaction".
3. **`sendOffsetsToTransaction(offsets, groupMetadata)`**: producer báo coordinator thêm group vào transaction (`AddOffsetsToTxn`), rồi gửi offset tới **group coordinator** (`TxnOffsetCommit`). Offset được ghi vào `__consumer_offsets` nhưng chưa có hiệu lực.
4. **`commitTransaction()`**: producer `flush` mọi record, gửi `EndTxn(COMMIT)` tới coordinator.
5. Coordinator ghi `PREPARE_COMMIT` vào `__transaction_state`. **Đây là điểm không quay lại**: từ đây transaction chắc chắn sẽ commit, kể cả coordinator chết (coordinator mới đọc lại trạng thái và làm tiếp).
6. Coordinator ghi **control marker COMMIT** vào từng partition tham gia (kể cả partition của `__consumer_offsets`) bằng `WriteTxnMarkers`.
7. Khi mọi marker đã ghi, coordinator ghi `COMPLETE_COMMIT`. Offset trong transaction có hiệu lực; consumer `read_committed` thấy record.

`abortTransaction()` đi cùng đường với ABORT. Nếu producer chết giữa chừng, transaction mở quá `transaction.timeout.ms` bị coordinator tự huỷ.

Kafka 4.0 tăng cường kiểm tra phía server (KIP-890): broker xác minh partition đã thuộc transaction trước khi nhận ghi, và client mới tăng epoch sau mỗi transaction, giảm khả năng xảy ra transaction treo do message tới muộn.

### 3.3 Control marker, LSO và `read_committed`

Consumer `read_committed` đọc partition như sau:

1. Broker chỉ trả dữ liệu tới **LSO**: offset đầu tiên của transaction còn mở sớm nhất trên partition (nếu không có transaction mở, LSO = HW).
2. Trong khoảng trả về có thể có record của transaction **đã huỷ**. Broker gửi kèm danh sách transaction bị huỷ trong khoảng đó (từ file chỉ mục `.txnindex` của segment).
3. Consumer client lọc bỏ record thuộc transaction bị huỷ và bỏ qua control marker.
4. Offset của control marker và record bị huỷ tạo **lỗ hổng** trong dãy offset mà ứng dụng thấy: không phải dấu hiệu mất dữ liệu.

Hệ quả thực tế: một transaction mở lâu (producer chậm, hoặc transaction "treo") **chặn** consumer `read_committed` ở LSO trên partition đó, kể cả với record của producer khác không dùng transaction. Lag của consumer tăng trong khi log vẫn có dữ liệu mới. Đây là sự cố đặc trưng của EOS (mục 4.6, 5.3).

### 3.4 Consume-transform-produce

Đây là trường hợp sử dụng chính của transaction Kafka:

```flow
title: Consume-transform-produce: kết quả và offset commit cùng nhau
actors: order-enricher, Transaction coordinator, order-enriched, Group coordinator
order-enricher -> order-enricher: poll order-events partition 3: offset 1200–1249 | Consumer isolation read_committed, không auto commit.
order-enricher -> order-enricher: beginTransaction()
order-enricher -> Transaction coordinator: AddPartitionsToTxn(order-enriched-3) | Lần đầu ghi vào partition này trong transaction.
order-enricher -> order-enriched: ghi 50 record đã enrich | Đã nằm trong log, consumer read_committed chưa thấy.
order-enricher -> Transaction coordinator: AddOffsetsToTxn(group order-enricher)
order-enricher -> Group coordinator: TxnOffsetCommit(order-events-3 = 1250) | Offset ghi nhưng chưa có hiệu lực.
order-enricher -> Transaction coordinator: EndTxn(COMMIT)
Transaction coordinator -> Transaction coordinator: ghi PREPARE_COMMIT | Điểm không quay lại.
Transaction coordinator -> order-enriched: control marker COMMIT
Transaction coordinator -> Group coordinator: control marker COMMIT cho offset
Transaction coordinator -> Transaction coordinator: ghi COMPLETE_COMMIT | Kết quả hiện ra và offset 1250 có hiệu lực cùng lúc.
note order-enricher: chết trước EndTxn: coordinator huỷ khi hết timeout hoặc khi instance mới init: kết quả bị huỷ, offset vẫn 1200, xử lý lại không trùng
```

Hai điều kiện để chuỗi này đúng: consumer đầu vào dùng `read_committed` (không đọc kết quả bị huỷ của bước trước trong pipeline), và offset được commit **qua transaction**, không qua consumer.

### 3.5 Zombie fencing

Zombie là instance cũ tưởng đã chết nhưng vẫn chạy: treo GC 2 phút, mất mạng tới coordinator nhưng vẫn tới được broker, pod cũ chưa bị kill khi pod mới đã chạy. Trong lúc nó "chết", group rebalance, instance mới nhận partition và xử lý; khi zombie sống lại, nó tiếp tục ghi kết quả và commit offset của lô cũ.

```flow
title: Instance cũ treo rồi sống lại bị fence khi instance mới cùng transactional.id khởi tạo
actors: Instance A (cũ), Instance B (mới), Transaction coordinator, order-enriched
Instance A (cũ) -> order-enriched: beginTransaction, ghi 30 record, epoch 7
Instance A (cũ) -> Instance A (cũ): GC dừng 2 phút | Group coi A đã chết và rebalance.
Instance B (mới) -> Transaction coordinator: initTransactions() với cùng transactional.id | Với EOS v1, id gắn theo partition đầu vào nên B dùng đúng id của A.
Transaction coordinator -> Transaction coordinator: epoch 7 → 8, huỷ transaction dở của epoch 7 | 30 record của A được đánh dấu ABORT.
Instance B (mới) -> order-enriched: xử lý lại lô từ committed offset, commit với epoch 8
Instance A (cũ) -> order-enriched: sống lại, ghi tiếp với epoch 7
order-enriched --> Instance A (cũ): từ chối: ProducerFencedException | Broker không nhận epoch cũ.
Instance A (cũ) -x Transaction coordinator: commitTransaction thất bại, A phải đóng producer
note order-enriched: consumer read_committed chỉ thấy kết quả của B, đúng một lần
```

Với **EOS v2** (KIP-447, Kafka 2.5+), không cần một `transactional.id` riêng cho mỗi partition đầu vào: mỗi thread consumer có một producer; khi gửi offset, producer kèm **metadata của consumer group** (generation, member id). Group coordinator từ chối offset của một thành viên có generation cũ, nên zombie bị chặn ở bước commit offset dù `transactional.id` khác nhau. Spring Kafka 3 và Kafka Streams (`exactly_once_v2`) dùng v2.

### 3.6 Chi phí của transaction

Mỗi transaction thêm:

- Một lượt `AddPartitionsToTxn` cho mỗi partition mới trong transaction, một lượt `EndTxn`, và các lượt ghi marker do coordinator thực hiện.
- Độ trễ đầu cuối: consumer phía sau chỉ thấy dữ liệu sau khi commit. Với Kafka Streams, khi bật EOS, `commit.interval.ms` mặc định giảm từ 30 giây xuống 100 ms để giữ độ trễ thấp.
- Một marker (một offset) mỗi partition mỗi transaction.

Vì vậy transaction nên gom **một lô** (vài chục tới vài nghìn record), không phải một record. Transaction cho từng record làm thông lượng giảm rõ rệt.

### 3.7 Ranh giới của EOS

EOS bao: ghi vào Kafka + commit offset Kafka, giữa các thành phần đều đọc `read_committed`. EOS **không** bao:

| Tác dụng phụ | Vì sao không | Cách đạt hiệu ứng đúng một lần |
|---|---|---|
| Ghi database | Transaction Kafka và transaction database là hai hệ thống riêng; không có commit hai pha chung | Consumer idempotent: khoá duy nhất theo id sự kiện trong cùng transaction database; hoặc lưu offset trong database |
| Gửi email, SMS | Không huỷ được email đã gửi | Bảng "đã gửi" với khoá nghiệp vụ, kiểm tra trước khi gửi |
| Gọi API đối tác | Không có rollback | Idempotency key gửi kèm, đối tác loại trùng |
| Ghi DB rồi phát sự kiện | Dual write | Transactional outbox (bài [Outbox và CDC](kafka-outbox-cdc)) |
| Consumer `read_uncommitted` phía sau | Đọc cả dữ liệu bị huỷ | Bắt buộc `read_committed` |

Hệ quả thực tế: trong đa số hệ thống nghiệp vụ, "exactly-once" đạt được bằng **at-least-once + idempotent** ở mỗi biên, còn transaction Kafka chỉ dùng cho các đoạn Kafka → Kafka. Câu trả lời phỏng vấn tốt luôn nói rõ ranh giới này.

### 3.8 Transaction trong listener container của Spring Kafka

Khi container có `KafkaTransactionManager`, mỗi lô đi qua các bước sau (Spring Kafka 3, `EOSMode.V2`):

1. Container `poll` một lô từ các partition được giao.
2. Container lấy một producer transaction từ `ProducerFactory`. Với EOS v2, producer gắn với **thread của container**; `transactional.id` là `transaction-id-prefix` cộng một hậu tố do factory quản lý, ổn định trong vòng đời container.
3. Container bắt đầu transaction và đặt producer vào ngữ cảnh transaction của thread (giống cách `DataSourceTransactionManager` gắn connection vào thread).
4. Listener được gọi; mọi `KafkaTemplate.send` trên thread này dùng **cùng** producer, nên tham gia transaction.
5. Listener trả về bình thường: container gọi `sendOffsetsToTransaction(offsets của lô, consumer.groupMetadata())` rồi `commitTransaction()`.
6. Listener ném ngoại lệ: container `abortTransaction()`, sau đó error handler quyết định (seek để thử lại, hoặc gọi recoverer). Với `DefaultErrorHandler` kèm `DeadLetterPublishingRecoverer`, lượt ghi vào DLT có thể nằm trong một transaction mới cùng offset của record được phục hồi, nên "đưa vào DLT" và "đi qua record" cũng nguyên tử.
7. Nếu `commitTransaction()` ném `ProducerFencedException` (instance đã bị coi là zombie), container đóng producer đó; lô sẽ được instance đang giữ partition xử lý.

Hai điểm khác với khi không có transaction: container **không** commit offset bằng consumer (`AckMode` bị bỏ qua cho phần commit, offset luôn đi qua transaction); và `KafkaTemplate` được dùng ngoài thread container (ví dụ trong một `@Scheduled`) không tự có transaction, phải dùng `executeInTransaction` hoặc `@Transactional` với `KafkaTransactionManager`.

Hệ quả thực tế: đừng chuyển việc gửi sang thread khác trong listener (`CompletableFuture.runAsync(() -> template.send(...))`): lượt gửi đó nằm ngoài transaction của lô, có thể hiện ra dù lô bị huỷ.

## 4. Sử dụng trong thực tế

### 4.1 Consume-transform-produce với Spring Kafka

```yaml
spring:
  kafka:
    producer:
      transaction-id-prefix: order-enricher-tx-
      acks: all
      properties:
        enable.idempotence: true
        transaction.timeout.ms: 30000
    consumer:
      group-id: order-enricher
      isolation-level: read_committed
      enable-auto-commit: false
      max-poll-records: 200
```

```java
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
class OrderEnricher {
    private final KafkaTemplate<String, Object> template;
    private final CustomerSnapshotCache customers;

    OrderEnricher(KafkaTemplate<String, Object> template, CustomerSnapshotCache customers) {
        this.template = template;
        this.customers = customers;
    }

    @KafkaListener(topics = "order-events")
    void enrich(OrderPlaced e) {
        var customer = customers.get(e.customerId());          // cache cục bộ, không gọi mạng chậm
        template.send("order-enriched", e.orderId(), EnrichedOrder.of(e, customer));
        // không commit thủ công: container gửi offset vào transaction rồi commit cùng kết quả
    }
}
```

Cơ chế: khi đặt `transaction-id-prefix`, Spring Boot tạo `KafkaTransactionManager` và gắn vào listener container. Mỗi lô `poll` chạy trong một transaction: container bắt đầu transaction, gọi listener (các lần `template.send` tham gia transaction đó), gửi offset của lô bằng `sendOffsetsToTransaction`, rồi commit. Listener ném ngoại lệ: transaction bị huỷ, error handler seek lại; kết quả đã gửi của lô bị đánh dấu ABORT.

Điểm quyết định:

- `isolation-level: read_committed`: `order-events` được ghi bởi producer có transaction ở nơi khác; không đọc phần bị huỷ.
- `transaction.timeout.ms: 30000`: lớn hơn thời gian xử lý một lô nhiều lần (200 record × vài ms), nhỏ hơn mặc định để transaction của instance chết bị huỷ nhanh, giảm thời gian LSO bị giữ.
- `max-poll-records: 200`: mỗi transaction một lô vừa phải; lô lớn hơn tăng độ trễ phía sau và thời gian giữ LSO.
- Listener không gọi mạng chậm trong transaction: thông tin khách được lấy từ cache dựng từ topic compact (bài [Lưu trữ](kafka-storage-retention)); gọi HTTP chậm kéo dài transaction và chặn consumer phía sau.

Kiểm chứng: log client có `Invoking InitProducerId` khi khởi động; metric producer `txn-commit-time-ns-total` tăng đều; consumer `read_committed` phía sau đọc thấy dữ liệu với độ trễ bằng chu kỳ lô.

### 4.2 Transaction chỉ phía producer: nhiều sự kiện nguyên tử

`checkout-service` cần phát `OrderPlaced` (topic `order-events`) và `StockReserved` cho từng SKU (topic `inventory-events`) như một khối: consumer không được thấy đơn mà không thấy giữ hàng.

```java
import java.util.List;

void publishCheckout(OrderPlaced order, List<StockReserved> reservations) {
    template.executeInTransaction(ops -> {
        ops.send("order-events", order.orderId(), order);
        for (StockReserved r : reservations) {
            ops.send("inventory-events", r.sku(), r);
        }
        return null;
    });
}
```

Điểm quyết định:

- `executeInTransaction` tự `begin`, commit khi callback trả về, abort khi ném ngoại lệ.
- Producer có `transaction-id-prefix` **chỉ** gửi được trong transaction (gọi `send` ngoài transaction ném `IllegalStateException`), trừ khi bật `allowNonTransactional`. Service vừa cần gửi transaction vừa cần gửi thường nên có hai `KafkaTemplate`.
- Consumer của cả hai topic phải `read_committed`; một consumer `read_uncommitted` vẫn có thể thấy `OrderPlaced` của transaction bị huỷ.

Nếu `checkout-service` còn ghi đơn vào PostgreSQL, transaction Kafka **không** gói được lượt ghi đó; xem mục 4.4.

### 4.3 Cấu hình consumer phía sau

Mọi consumer đọc topic có producer transaction cần `isolation.level=read_committed`. Kiểm tra theo danh sách group:

```bash
kafka-consumer-groups.sh --bootstrap-server kafka-1:9092 --describe --group revenue-aggregator --members --verbose
```

Lệnh không in `isolation.level`; ShopNow đưa nó vào test cấu hình của từng service (giống mục 4.8 bài [Producer không mất message](kafka-producer-reliability)). Dấu hiệu một consumer đang `read_uncommitted` trên topic có transaction: số record nó xử lý lớn hơn số record của consumer `read_committed` cùng topic sau mỗi sự cố của producer.

### 4.4 Kafka cộng database: consumer idempotent

`revenue-aggregator` ghi doanh thu vào bảng PostgreSQL. Transaction Kafka không giúp được; cách làm là **ghi offset hoặc id sự kiện vào cùng transaction database**:

```sql
CREATE TABLE processed_events (
  consumer   varchar NOT NULL,
  event_id   varchar NOT NULL,
  processed_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (consumer, event_id)
);
```

```java
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class RevenueAggregator {
    private final JdbcClient jdbc;

    RevenueAggregator(JdbcClient jdbc) { this.jdbc = jdbc; }

    @KafkaListener(topics = "order-enriched", groupId = "revenue-aggregator")
    @Transactional("transactionManager")                       // transaction database (JDBC)
    void on(EnrichedOrder o) {
        int inserted = jdbc.sql("""
                INSERT INTO processed_events (consumer, event_id) VALUES ('revenue', :id)
                ON CONFLICT DO NOTHING""")
            .param("id", o.eventId()).update();
        if (inserted == 0) return;                              // đã xử lý: bỏ qua bản trùng
        jdbc.sql("""
                INSERT INTO revenue_hourly (hour, region, amount) VALUES (:h, :r, :a)
                ON CONFLICT (hour, region) DO UPDATE SET amount = revenue_hourly.amount + EXCLUDED.amount""")
            .param("h", o.placedHour()).param("r", o.region()).param("a", o.total())
            .update();
    }
}
```

Điểm quyết định:

- Đánh dấu đã xử lý và cộng doanh thu **trong cùng transaction database**: hoặc cả hai, hoặc không gì.
- Offset Kafka được commit **sau** khi transaction database commit (at-least-once); nếu chết giữa hai bước, record được giao lại và bị bỏ qua nhờ `processed_events`.
- `eventId` do producer sinh một lần (UUID lúc tạo sự kiện), không dùng `(topic, partition, offset)` nếu topic có thể bị phát lại sang offset mới (từ DLT, từ backfill).
- Bảng `processed_events` cần dọn định kỳ (giữ lâu hơn khả năng giao lại tối đa, ví dụ 30 ngày).

Biến thể: lưu **offset** vào database thay cho id sự kiện (bảng `consumer_offsets(group, topic, partition, offset)` cập nhật cùng transaction) và `seek` tới offset đó khi được gán partition. Cách này cho exactly-once thật với một database, đổi lại phải tự quản lý `seek` khi rebalance.

### 4.5 Kafka Streams với `exactly_once_v2`

`revenue-aggregator` thế hệ hai được viết lại bằng Kafka Streams, ghi kết quả vào topic `revenue-hourly`:

```yaml
spring:
  kafka:
    streams:
      application-id: revenue-aggregator
      properties:
        processing.guarantee: exactly_once_v2
        commit.interval.ms: 100
        replication.factor: 3
```

Streams tự dùng transaction cho mỗi lần commit: kết quả đầu ra, cập nhật changelog của state store, và offset đầu vào cùng nguyên tử. Yêu cầu broker từ 2.5 và cluster có ít nhất 3 broker cho topic nội bộ. Kết quả cuối cùng ghi ra ngoài (database báo cáo) vẫn cần sink idempotent, ví dụ connector JDBC ở chế độ upsert theo khoá `(hour, region)`.

### 4.6 Phát hiện và xử lý transaction treo

Triệu chứng: lag của consumer `read_committed` trên một partition tăng mãi dù producer vẫn ghi và consumer vẫn chạy. Điều tra bằng `kafka-transactions.sh` (Kafka 3.0+):

```bash
# Liệt kê transaction đang mở và trạng thái
kafka-transactions.sh --bootstrap-server kafka-1:9092 list

# Tìm transaction treo trên một broker (mở lâu bất thường)
kafka-transactions.sh --bootstrap-server kafka-1:9092 find-hanging --broker-id 3 --max-transaction-timeout 15

# Xem transaction đang giữ một partition
kafka-transactions.sh --bootstrap-server kafka-1:9092 describe-producers --topic order-enriched --partition 3

# Huỷ thủ công transaction treo (dùng thông tin producer từ lệnh trên)
kafka-transactions.sh --bootstrap-server kafka-1:9092 abort --topic order-enriched --partition 3 \
  --producer-id 4021 --producer-epoch 7 --coordinator-epoch 12
```

Điểm quyết định: chỉ huỷ thủ công khi đã chắc producer tương ứng không còn hoạt động (đã kiểm tra pod, log); huỷ transaction của producer đang sống làm nó lỗi ở lần commit. Sau khi huỷ, LSO tiến lên và consumer `read_committed` đọc tiếp ngay.

### 4.7 Kiểm thử exactly-once

Test tích hợp với Testcontainers:

1. Gửi 10.000 `OrderPlaced` có `eventId` duy nhất vào `order-events`.
2. Chạy `order-enricher`; trong lúc xử lý, dừng đột ngột container ứng dụng ở thời điểm ngẫu nhiên 3 lần (hoặc trong cùng JVM: `container.stop()` không chờ, kèm làm listener ném lỗi ngẫu nhiên 1%).
3. Đọc `order-enriched` từ đầu với consumer `read_committed`; đếm theo `eventId`.
4. Khẳng định: đúng 10.000 `eventId` khác nhau, mỗi cái xuất hiện đúng một lần.
5. Đọc lại bằng consumer `read_uncommitted`: số record lớn hơn 10.000 (phần bị huỷ vẫn nằm trong log), chứng minh test thật sự đã đi qua đường huỷ.

Bước 5 hay bị bỏ qua, nhưng thiếu nó thì test có thể "qua" chỉ vì không có sự cố nào xảy ra.

### 4.8 Metric cần theo dõi

| Metric | Nguồn | Ý nghĩa |
|---|---|---|
| `txn-commit-time-ns-total`, `txn-abort-time-ns-total` | Producer | Tỉ lệ huỷ tăng là dấu hiệu lỗi xử lý hoặc fencing |
| `ProducerFencedException` trong log | Producer | Có zombie hoặc hai instance cùng id |
| Lag `read_committed` theo partition | Consumer | Tăng ở một partition trong khi các partition khác bình thường: transaction treo |
| `kafka.server:type=transaction-coordinator-metrics` | Broker | Số transaction đang mở, thời gian commit |
| `PartitionsWithLateTransactionsCount` | Broker | Partition có transaction mở vượt timeout tối đa: transaction treo |

### 4.9 Bật transaction cho pipeline đang chạy

`order-enricher` đang chạy at-least-once với hàng chục consumer phía sau. Bật transaction là một thay đổi có thứ tự, vì phía sau phải sẵn sàng trước phía trước:

1. **Phía sau trước**: chuyển mọi consumer của `order-enriched` sang `read_committed`. Khi producer chưa dùng transaction, `read_committed` hoạt động y như `read_uncommitted` (không có transaction nào để lọc), nên bước này an toàn và có thể triển khai từ từ.
2. **Kiểm tra topic nội bộ**: `__transaction_state` có RF 3 và `min.insync.replicas` 2; ACL cho phép `transactional.id` với tiền tố `order-enricher-tx-` (quyền `Write` và `Describe` trên tài nguyên `TransactionalId`), nếu cluster bật ACL.
3. **Phía trước sau**: deploy `order-enricher` với `transaction-id-prefix` và `isolation-level: read_committed`. Trong lúc deploy cuốn chiếu, instance cũ (không transaction) và mới (có transaction) cùng tồn tại trong một group; điều này ổn vì mỗi partition chỉ thuộc một instance tại một thời điểm.
4. **Quan sát**: độ trễ đầu cuối tăng thêm khoảng một chu kỳ lô; tỉ lệ abort gần 0; lag phía sau không có partition đứng yên.
5. **Quay lại** nếu cần: bỏ `transaction-id-prefix` và deploy lại; consumer phía sau vẫn để `read_committed` cũng không sao.

Điểm quyết định: làm ngược thứ tự (bật transaction trước khi consumer phía sau chuyển `read_committed`) mở ra một cửa sổ mà consumer phía sau đọc cả dữ liệu bị huỷ, đúng loại trùng lặp mà ta đang muốn loại bỏ.

Cách kiểm chứng sau khi bật: chạy lại bài test ở mục 4.7 trên staging với tải thật, và so sánh số liệu `revenue-hourly` với đối soát kế toán trong một tuần; độ lệch phải về 0 ở phần dữ liệu đi qua pipeline Kafka (phần còn lệch, nếu có, nằm ở các biên ngoài Kafka).

## 5. Bẫy thường gặp và sự cố

### 5.1 Tưởng EOS bao trùm database và email

- **Triệu chứng:** bật `exactly_once_v2` và transaction, nhưng doanh thu trong database vẫn lệch và khách vẫn nhận hai email sau mỗi sự cố.
- **Nguyên nhân gốc:** transaction Kafka chỉ bao ghi Kafka và offset; ghi database và gửi email nằm ngoài.
- **Khắc phục ngay:** thêm bảng đã xử lý trong cùng transaction database; khoá idempotent cho email.
- **Phòng ngừa:** trong tài liệu thiết kế, mỗi biên ra ngoài Kafka ghi rõ cơ chế idempotent của nó.

### 5.2 `transactional.id` ngẫu nhiên

- **Triệu chứng:** sau mỗi lần deploy, consumer `read_committed` phía sau đứng khoảng 60 giây; đôi khi có kết quả trùng khi instance cũ chưa tắt hẳn.
- **Nguyên nhân gốc:** id gồm UUID sinh lúc khởi động; instance mới không fence được transaction dở của instance cũ, phải chờ `transaction.timeout.ms` để coordinator huỷ, trong lúc đó LSO bị giữ.
- **Khắc phục ngay:** dùng `transaction-id-prefix` cố định và để Spring Kafka thêm hậu tố.
- **Phòng ngừa:** review cấu hình; với EOS v2 fencing qua group metadata giảm rủi ro trùng, nhưng id ổn định vẫn giúp dọn transaction dở nhanh.

### 5.3 Transaction treo chặn consumer `read_committed`

- **Triệu chứng:** lag một partition của `order-enriched` tăng liên tục trong nhiều giờ; producer bình thường; consumer không có lỗi.
- **Nguyên nhân gốc:** một transaction mở không bao giờ đóng (lỗi client hoặc broker ở các phiên bản cũ, message tới muộn sau khi transaction đã kết thúc); LSO đứng yên.
- **Khắc phục ngay:** `kafka-transactions.sh find-hanging` rồi `abort` (mục 4.6).
- **Phòng ngừa:** nâng broker và client lên phiên bản có các bản vá KIP-890; cảnh báo theo `PartitionsWithLateTransactionsCount` và lag theo partition.

### 5.4 Consumer `read_uncommitted` đọc dữ liệu bị huỷ

- **Triệu chứng:** sau một đợt `order-enricher` khởi động lại nhiều lần, `analytics` đếm số đơn nhiều hơn thực tế.
- **Nguyên nhân gốc:** `analytics` dùng mặc định `read_uncommitted`, đọc cả kết quả của các transaction bị huỷ.
- **Khắc phục ngay:** đổi sang `read_committed`, tính lại khoảng bị ảnh hưởng.
- **Phòng ngừa:** mọi consumer của topic có transaction phải `read_committed`; ghi vào tài liệu topic và test cấu hình.

### 5.5 Transaction cho từng record làm thông lượng sụp

- **Triệu chứng:** bật transaction cho `clickstream-router`, thông lượng giảm từ 20.000 xuống vài trăm record/giây.
- **Nguyên nhân gốc:** mỗi record một transaction: mỗi record thêm `AddPartitionsToTxn`, `EndTxn`, marker.
- **Khắc phục ngay:** gom theo lô (`AckMode.BATCH` với container transaction, `max-poll-records` vài trăm).
- **Phòng ngừa:** chỉ dùng transaction khi trùng lặp gây hại; đo trước khi bật.

### 5.6 Xử lý vượt `transaction.timeout.ms`

- **Triệu chứng:** log có `ProducerFencedException` hoặc `InvalidProducerEpochException` khi commit, lô bị xử lý lại, rồi lặp lại.
- **Nguyên nhân gốc:** lô xử lý lâu hơn `transaction.timeout.ms`; coordinator huỷ transaction và tăng epoch; producer bị coi là cũ.
- **Khắc phục ngay:** giảm `max-poll-records` hoặc tăng timeout (tối đa `transaction.max.timeout.ms` của broker, mặc định 15 phút).
- **Phòng ngừa:** không gọi phụ thuộc chậm trong transaction; tính thời gian lô như với `max.poll.interval.ms`.

:::pitfall Dùng `ChainedKafkaTransactionManager` và tin là có commit hai pha
Ghép transaction database và transaction Kafka bằng cách commit lần lượt (dù qua lớp tiện ích nào) vẫn là "best effort": nếu tiến trình chết giữa hai lần commit, một bên đã commit, bên kia không. Spring đã đánh dấu `ChainedKafkaTransactionManager` lỗi thời. Hãy chọn một bên làm nguồn sự thật và làm bên kia idempotent.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách | Phạm vi đúng một lần | Chi phí | Dùng khi |
|---|---|---|---|
| At-least-once + consumer idempotent | Mọi đích có khoá duy nhất | Bảng đã xử lý, dọn dẹp | Mặc định cho consumer ghi database |
| Transaction Kafka (EOS) | Kafka → Kafka | Độ trễ, marker, vận hành transaction treo | Pipeline biến đổi, tổng hợp |
| Kafka Streams `exactly_once_v2` | Đầu vào, state store, đầu ra Kafka | Như trên, đóng gói sẵn | Stream processing có trạng thái |
| Offset lưu trong database | Kafka → một database | Tự quản lý seek | Một đích duy nhất, cần chính xác tuyệt đối |
| Outbox + CDC | Database → Kafka | Hạ tầng CDC | Phát sự kiện từ thay đổi database |

| Câu hỏi | Nếu có | Thì |
|---|---|---|
| Đích có phải Kafka? | Có | Transaction hoặc Streams EOS |
| Đích là một database? | Có | Consumer idempotent hoặc offset trong database |
| Có tác dụng phụ không huỷ được? | Có | Khoá idempotent theo nghiệp vụ, chấp nhận at-least-once |
| Trùng lặp có hại? | Không | Không cần EOS |

## 7. Vận hành production

- **Topic `__transaction_state`**: RF 3, `transaction.state.log.min.isr=2`; cluster từng chạy một broker có thể đã tạo nó với RF 1.
- **Timeout**: `transaction.timeout.ms` của client nhỏ (30–60 giây) để transaction của instance chết bị huỷ nhanh; `transaction.max.timeout.ms` của broker giới hạn trần.
- **Cảnh báo**: lag `read_committed` theo partition, `PartitionsWithLateTransactionsCount` > 0, tỉ lệ abort tăng, `ProducerFencedException` xuất hiện ngoài giờ deploy.
- **Runbook transaction treo**: `find-hanging` → xác nhận producer không còn sống → `abort` → theo dõi LSO tiến lên; ghi nhận phiên bản broker và client để báo lỗi nếu cần.
- **Nâng cấp**: giữ broker và client ở phiên bản có các bản vá transaction mới nhất của nhánh đang dùng; transaction là khu vực có nhiều sửa lỗi qua các phiên bản 3.x và 4.0.
- **`transactional.id` hết hạn**: id không hoạt động quá `transactional.id.expiration.ms` (7 ngày) bị xoá trạng thái; bình thường không ảnh hưởng, nhưng job chạy theo đợt sẽ nhận PID mới mỗi lần.
- **Quan sát độ trễ**: đo khoảng thời gian từ timestamp record đầu vào tới lúc consumer `read_committed` phía sau xử lý; transaction lớn làm khoảng này tăng tuyến tính theo kích thước lô.

## 8. Góc phỏng vấn

:::interview "Kafka có exactly-once không? Triển khai exactly-once đầu cuối thế nào?"
Có, trong phạm vi Kafka: idempotent producer chống trùng do retry; transaction gói các lượt ghi nhiều partition cùng offset consumer thành một đơn vị nguyên tử bằng transaction coordinator và control marker; consumer `read_committed` chỉ đọc tới LSO và bỏ dữ liệu bị huỷ. Kafka Streams bật bằng `exactly_once_v2`. Nó không bao database, email hay API ngoài. Đầu cuối thực tế là ghép từng biên: database → Kafka bằng outbox/CDC, Kafka → Kafka bằng transaction, Kafka → database bằng consumer idempotent ghi id sự kiện cùng transaction database (hoặc lưu offset trong database), tác dụng phụ ngoài bằng idempotency key. Tức là at-least-once cộng idempotent ở mọi biên.
:::

:::interview "Transaction trong Kafka và zombie fencing: transactional.id, epoch, read_committed."
`transactional.id` là định danh ổn định của producer logic; `initTransactions` tìm coordinator, giữ PID và tăng epoch, huỷ transaction dở của epoch trước; broker từ chối mọi request mang epoch cũ nên instance cũ sống lại (zombie) nhận `ProducerFencedException`. Commit đi qua `PREPARE_COMMIT` (điểm không quay lại), ghi marker COMMIT vào từng partition kể cả `__consumer_offsets`, rồi `COMPLETE_COMMIT`. Consumer `read_committed` chỉ đọc tới LSO, lọc record của transaction bị huỷ; transaction mở lâu chặn đọc. EOS v2 fence thêm bằng metadata của consumer group khi commit offset, nên một producer mỗi thread là đủ.
:::

## Key takeaways

- EOS của Kafka là: idempotent producer + transaction (ghi nhiều partition và offset nguyên tử) + consumer `read_committed`.
- Transaction không ngăn ghi, chỉ quyết định có được nhìn thấy; consumer `read_uncommitted` vẫn thấy phần bị huỷ.
- `transactional.id` ổn định để fence zombie và dọn transaction dở; transaction treo chặn consumer ở LSO.
- Gom transaction theo lô, không theo record; giữ thời gian lô xa `transaction.timeout.ms`.
- EOS dừng ở biên Kafka: database, email, API ngoài cần consumer idempotent, outbox, idempotency key.
