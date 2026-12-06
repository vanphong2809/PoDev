---
id: art-kafka-partitioning-ordering
slug: kafka-partitioning-ordering
title: "Partition và thứ tự trong Kafka: chọn key, số partition, hot partition"
summary: "Kafka chỉ đảm bảo thứ tự trong một partition: partitioner chọn partition thế nào, chọn key và số partition, điều gì làm hỏng thứ tự (thêm partition, retry, xử lý song song), hot partition và cách consumer tự bảo vệ."
topic: kafka
subtopic: "Core"
level: intermediate
readTimeMin: 26
tags: [kafka, partition, ordering, partition-key, hot-partition, partitioner]
updatedAt: 2026-11-13
relatedQuestions: [q-kafka-04, q-kafka-21]
relatedArticles: [spring-kafka-basics, kafka-producer-reliability, kafka-consumer-rebalancing, kafka-error-handling, kafka-real-world-problems, kafka-operations-tuning, kafka-event-design-schema, kafka-fundamentals, kafka-topic-management]
---

"Kafka đảm bảo thứ tự" là một nửa sự thật dễ gây sự cố nhất trong hệ sinh thái này. Kafka đảm bảo thứ tự **trong một partition**, với **một producer**, khi **consumer xử lý tuần tự**. Bỏ một trong ba điều kiện đó, sự kiện "đơn bị huỷ" có thể được xử lý trước "đơn được tạo". Bài này giải thích cách record được đưa vào partition, những thao tác tưởng vô hại nào làm hỏng thứ tự, cách chọn key và số partition, và cách xử lý partition nóng mà không đánh đổi mất thứ tự.

## 1. Tổng quan: partition key và thứ tự là gì, tại sao cần

Mục này trả lời: khi nào thứ tự quan trọng, Kafka cho ta công cụ gì để giữ nó, và cái giá của công cụ đó.

### 1.1 Vấn đề cần giải quyết

Các sự cố về thứ tự ở **ShopNow**:

- `search-indexer` hiển thị đơn đã huỷ là "đang giao": `OrderCancelled` được xử lý trước `OrderShipped` của cùng đơn.
- Sau khi tăng `order-events` từ 12 lên 24 partition để chịu tải Tết, trong 10 phút đầu khoảng 1.800 đơn có trạng thái sai.
- Một người bán lớn chiếm 35% đơn trong đợt khuyến mãi; topic `seller-order-events` dùng `sellerId` làm key, một partition tụt lag 3 giờ trong khi các partition khác rảnh.

### 1.2 Partition key là gì

**Key** của record quyết định nó vào partition nào. Cùng key thì cùng partition (khi số partition không đổi), và trong một partition record được ghi, lưu và đọc theo đúng thứ tự offset. Vì vậy key là cách bạn nói với Kafka: "những sự kiện này cần giữ thứ tự với nhau".

Hình dung một bưu cục với 12 băng chuyền. Mỗi thùng hàng dán mã khách; máy phân loại tính mã khách ra số băng chuyền. Mọi thùng của cùng khách đi cùng băng chuyền, ra theo thứ tự đưa vào. Thùng của hai khách khác nhau ở hai băng chuyền không có thứ tự gì với nhau. Thêm băng chuyền thứ 13: máy tính lại, thùng của một số khách chuyển sang băng chuyền mới trong khi thùng cũ của họ vẫn còn trên băng chuyền cũ.

### 1.3 Dùng để làm gì

- **Giữ thứ tự theo thực thể**: mọi sự kiện của một đơn, một tài khoản, một sản phẩm.
- **Gom dữ liệu cho consumer có trạng thái**: consumer tính tổng theo khách cần mọi sự kiện của khách đó tới cùng một instance.
- **Log compaction**: giữ bản mới nhất theo key.
- **Song song hoá**: nhiều key khác nhau xử lý song song trên nhiều partition.

### 1.4 Khi nào cần thứ tự và khi nào không

Cần khi sự kiện sau **phụ thuộc** trạng thái do sự kiện trước tạo ra (chuyển trạng thái đơn, số dư tài khoản, cập nhật tồn kho dạng "đặt về giá trị"). Không cần khi sự kiện độc lập hoặc giao hoán (đếm lượt xem, ghi log, sự kiện mang toàn bộ trạng thái có kèm phiên bản). Thứ tự có cái giá: song song bị giới hạn theo key, partition nóng khi key lệch, và không thể tăng partition tuỳ ý. Đừng trả cái giá đó khi không cần.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Producer không mất message](kafka-producer-reliability), [Consumer group và rebalance](kafka-consumer-rebalancing).

- **Mục 2**: thuật ngữ.
- **Mục 3**: partitioner; phạm vi đảm bảo thứ tự; những gì phá thứ tự; chọn key; chọn số partition; hot partition; consumer tự bảo vệ bằng phiên bản.
- **Mục 4**: bảng key cho các topic ShopNow, tính partition của một key, guard theo phiên bản, phát hiện partition nóng, tăng partition an toàn, partitioner riêng cho người bán lớn, kiểm thử thứ tự.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Partition key** | Giá trị quyết định partition | `orderId` |
| **Partitioner** | Thành phần chọn partition trong producer | Partitioner mặc định dùng murmur2 |
| **Sticky partitioning** | Record không key được gửi dồn vào một partition tới khi đầy batch | Kafka 2.4+, cải tiến ở 3.3 |
| **Hot partition** | Partition nhận tải lớn hơn hẳn phần còn lại | Partition của người bán lớn |
| **Key skew** | Phân bố key lệch | 1 key chiếm 35% record |
| **Salting** | Thêm hậu tố vào key để rải ra nhiều partition | `seller-42#3` |
| **Per-key ordering** | Thứ tự chỉ cần giữ giữa các record cùng key | Sự kiện của cùng đơn |
| **Entity version** | Số phiên bản tăng dần của thực thể trong sự kiện | `version: 7` |

**Mô hình tư duy:** thứ tự trong Kafka là một **chuỗi ba mắt xích**: producer ghi theo thứ tự (một producer, idempotence giữ thứ tự khi retry), partition lưu theo thứ tự (cùng key cùng partition), consumer xử lý theo thứ tự (một thread mỗi partition, không retry vượt lên). Mắt xích nào đứt thì thứ tự mất, và Kafka không báo lỗi gì cả.

## 3. Cơ chế hoạt động

Mục này đi từ cách producer chọn partition, qua từng mắt xích của chuỗi thứ tự, tới cách chọn key, số partition và xử lý key lệch.

### 3.1 Partitioner chọn partition thế nào

Từ Kafka 3.3 (KIP-794), producer dùng partitioner tích hợp khi `partitioner.class` không đặt:

1. **Record có chỉ định partition**: dùng luôn.
2. **Record có key** (và `partitioner.ignore.keys=false`, mặc định): `partition = toPositive(murmur2(keyBytes)) % numPartitions`. `keyBytes` là key **sau khi serialize**, nên cùng chuỗi nhưng serializer khác (String và JSON có dấu ngoặc kép) cho partition khác.
3. **Record không key**: chọn một partition và gửi dồn vào đó tới khi đủ `batch.size` byte, rồi chuyển partition khác. Với `partitioner.adaptive.partitioning.enable=true` (mặc định), partition trên broker đang chậm được chọn ít hơn. Kết quả: đều về lâu dài, tạo batch to, nhưng không có quan hệ giữa record và partition.
4. **Partitioner tuỳ biến**: cài `org.apache.kafka.clients.producer.Partitioner`, đặt `partitioner.class`.

Hai hệ quả quan trọng:

- Kết quả phụ thuộc `numPartitions` hiện tại mà producer biết qua metadata. Đổi số partition là đổi vị trí của hầu hết key.
- Client không phải Java (librdkafka trong Go, Python, Node) mặc định dùng hàm hash khác (`consistent_random` dựa trên CRC32). Hai service viết bằng hai ngôn ngữ cùng ghi một topic theo cùng key có thể đưa key đó vào **hai partition khác nhau**, trừ khi cấu hình librdkafka `partitioner=murmur2_random`.

### 3.2 Phạm vi đảm bảo thứ tự

Kafka đảm bảo: hai record được **một producer** gửi tới **cùng một partition**, record gửi trước có offset nhỏ hơn, và consumer đọc theo thứ tự offset. Cụ thể từng mắt xích:

1. **Phía producer**: idempotence (mặc định) giữ thứ tự khi retry với tối đa 5 request in-flight (bài [Producer không mất message](kafka-producer-reliability)). Hai producer khác nhau (hai instance `order-service`) ghi cùng key: thứ tự là thứ tự **tới broker**, không phải thứ tự xảy ra nghiệp vụ.
2. **Phía partition**: offset tăng dần, không đổi.
3. **Phía consumer**: listener container của Spring Kafka xử lý record của một partition tuần tự trên một thread. Thứ tự giữ nguyên nếu listener không chuyển việc sang thread khác và nếu lỗi không đẩy record ra sau.

Sơ đồ dưới cho thấy chuỗi đầy đủ khi mọi mắt xích còn nguyên.

```flow
title: Sự kiện cùng orderId vào cùng partition, xử lý đúng thứ tự
actors: order-service, Partition 7, search-indexer, Elasticsearch
order-service -> Partition 7: OrderPlaced key ORD-5501 | murmur2("ORD-5501") % 12 = 7.
order-service -> Partition 7: OrderShipped key ORD-5501 | Cùng key, cùng partition, offset lớn hơn.
order-service -> Partition 7: OrderCancelled key ORD-5501 | Ví dụ giao thất bại, khách huỷ.
search-indexer -> Partition 7: poll() | Một thread duy nhất của group search-indexer giữ partition 7.
Partition 7 --> search-indexer: ba record theo thứ tự offset 310, 311, 312
search-indexer -> Elasticsearch: cập nhật ORD-5501: PLACED
search-indexer -> Elasticsearch: cập nhật ORD-5501: SHIPPED
search-indexer -> Elasticsearch: cập nhật ORD-5501: CANCELLED | Trạng thái cuối đúng.
note search-indexer: nếu đẩy ba record sang thread pool, lần ghi cuối có thể là SHIPPED
```

Hệ quả thực tế: "thứ tự" là thuộc tính của **cả hệ thống**, không chỉ của Kafka. Một thay đổi nhỏ ở consumer (xử lý song song) phá hỏng nó mà không cần chạm vào Kafka.

### 3.3 Những gì phá thứ tự

| Nguyên nhân | Cơ chế | Ví dụ |
|---|---|---|
| Không có key | Record của cùng thực thể rải ra nhiều partition | `send(topic, event)` |
| Tăng số partition | `hash % N` đổi khi N đổi: record mới của key sang partition khác trong khi record cũ còn chưa xử lý ở partition cũ | 12 → 24 partition |
| Retry không idempotence | Batch sau vượt batch trước | `max.in.flight=5`, idempotence tắt |
| Retry không chặn ở consumer | Record lỗi chuyển sang topic retry, record sau của cùng key được xử lý trước | `@RetryableTopic` |
| Xử lý song song trong consumer | Thread pool không theo key | `executor.submit(...)` |
| Nhiều producer cùng key | Thứ tự tới broker khác thứ tự nghiệp vụ | Hai pod cùng cập nhật một đơn |
| Sự kiện trên nhiều topic | Không có thứ tự giữa topic | `order-events` và `payment-events` |
| Phát lại từ DLT | Record cũ được ghi lại vào topic sau record mới | Phát lại thủ công |
| Producer khác ngôn ngữ | Hàm hash khác | Java và librdkafka |

Trường hợp tăng partition đáng xem kỹ vì nó xảy ra **đúng lúc** hệ thống chịu tải cao nhất:

```flow
title: Tăng partition làm sự kiện mới của một đơn sang partition khác
actors: order-service, Partition 7, Partition 19, search-indexer
order-service -> Partition 7: OrderPlaced ORD-8800 | 12 partition: hash % 12 = 7.
note Partition 7: partition 7 đang có lag 40.000 record, OrderPlaced chưa được xử lý
order-service -> order-service: admin tăng order-events lên 24 partition | Producer làm mới metadata trong vài phút (metadata.max.age.ms).
order-service -> Partition 19: OrderCancelled ORD-8800 | Giờ hash % 24 = 19: cùng key nhưng partition khác.
search-indexer -> Partition 19: consumer của partition 19 rảnh, đọc ngay
Partition 19 --> search-indexer: OrderCancelled ORD-8800
search-indexer -> search-indexer: cập nhật ORD-8800: CANCELLED
search-indexer -> Partition 7: vài phút sau mới tới OrderPlaced ORD-8800
search-indexer -> search-indexer: cập nhật ORD-8800: PLACED | Trạng thái cuối sai: đơn huỷ hiện là mới đặt.
note search-indexer: chặn bằng: guard phiên bản ở consumer, hoặc chỉ tăng partition sau khi đã xả hết lag
```

### 3.4 Chọn key

Nguyên tắc: key là **đơn vị nhỏ nhất cần giữ thứ tự**.

- Quá to (cả topic một key, hoặc key là `tenantId` của một hệ thống ít tenant): mọi thứ dồn vào một vài partition, mất song song.
- Quá nhỏ (key là `eventId` ngẫu nhiên): đều tuyệt đối nhưng không còn thứ tự theo thực thể; khi đó dùng key null còn hiệu quả hơn (batch to hơn).
- Đúng: id của **aggregate** mà sự kiện thay đổi. `order-events` → `orderId`; `inventory-events` → `sku`; `account-events` → `accountId`.

Câu hỏi khó: sự kiện liên quan tới hai thực thể (chuyển tiền từ tài khoản A sang B; đơn hàng làm thay đổi tồn kho nhiều SKU). Không có key nào giữ thứ tự cho cả hai. Cách làm: phát hai sự kiện riêng theo từng thực thể (`AccountDebited` key A, `AccountCredited` key B), hoặc giữ thứ tự theo thực thể chính và để consumer phía còn lại chịu được thứ tự bất kỳ.

### 3.5 Chọn số partition

Số partition giới hạn song song của mỗi group và thông lượng của topic. Các yếu tố:

1. **Song song của consumer**: số partition ≥ số consumer tối đa bạn cần trong group đông nhất.
2. **Thông lượng**: một partition ghi được khoảng vài chục MB/giây trên phần cứng phổ thông, nhưng nút thắt thường là consumer.
3. **Tương lai**: không giảm được, tăng thì phá thứ tự theo key. Chọn dư cho 1–2 năm.
4. **Chi phí**: mỗi partition là vài file mở, bộ nhớ chỉ mục, công việc replication; failover phải chọn leader cho từng partition. Với KRaft, giới hạn số partition mỗi cluster đã cao hơn nhiều so với thời ZooKeeper, nhưng hàng nghìn partition cho một topic nhỏ vẫn là lãng phí.

ShopNow dùng mức chuẩn: 12 partition cho topic nghiệp vụ thông thường, 24–48 cho topic tải cao (`order-events`, `clickstream`), 3–6 cho topic ít dữ liệu. Con số chia hết cho nhiều ước (12, 24, 48) giúp chia đều khi số consumer là 2, 3, 4, 6.

### 3.6 Hot partition và key lệch

Key lệch tạo partition nóng: một partition nhận nhiều dữ liệu hơn hẳn. Hậu quả: consumer của partition đó tụt lag trong khi consumer khác rảnh; thêm consumer không giúp gì; leader của partition đó tốn băng thông hơn.

Các hướng xử lý, theo mức đánh đổi thứ tự:

1. **Chọn key mịn hơn** nếu nghiệp vụ cho phép: `seller-order-events` dùng `orderId` thay vì `sellerId`, nếu không cần thứ tự giữa các đơn của cùng người bán.
2. **Salting có kiểm soát**: key `sellerId#bucket` với `bucket = hash(orderId) % 8` cho người bán lớn. Thứ tự theo đơn vẫn giữ (cùng đơn cùng bucket), thứ tự giữa các đơn khác nhau của cùng người bán mất.
3. **Tách topic hoặc partitioner riêng** cho key lớn đã biết: người bán lớn có dải partition riêng.
4. **Song song trong consumer theo key con**: giữ partition như cũ nhưng consumer xử lý song song các key khác nhau trong cùng partition (bài [Bài toán thực tế](kafka-real-world-problems)).

Hệ quả thực tế: theo dõi phân bố theo partition, không chỉ tổng lag. Một topic có tổng lag thấp vẫn có thể có một partition tụt hàng giờ.

### 3.7 Consumer tự bảo vệ bằng phiên bản

Vì chuỗi thứ tự dễ đứt, consumer quan trọng nên tự kiểm tra:

1. Producer đưa **phiên bản** của thực thể vào sự kiện (cột `version` của bảng `orders` với optimistic locking, tăng mỗi lần cập nhật).
2. Consumer giữ phiên bản cuối đã áp dụng cho mỗi thực thể.
3. Sự kiện có phiên bản ≤ phiên bản đã áp dụng: bỏ qua (cũ hoặc trùng).
4. Sự kiện có phiên bản lớn hơn: áp dụng. Nếu sự kiện mang **toàn bộ trạng thái** (event-carried state transfer), nhảy cóc phiên bản vẫn đúng; nếu chỉ mang thay đổi, nhảy cóc nghĩa là thiếu sự kiện ở giữa, cần chờ hoặc đọc lại trạng thái từ nguồn.

Hệ quả thực tế: guard phiên bản biến lỗi thứ tự từ "dữ liệu sai âm thầm" thành "sự kiện cũ bị bỏ qua", đồng thời chống trùng lặp. Nó rẻ và nên là mặc định cho consumer cập nhật trạng thái.

## 4. Sử dụng trong thực tế

### 4.1 Bảng key cho các topic của ShopNow

| Topic | Key | Lý do | Partition |
|---|---|---|---|
| `order-events` | `orderId` | Chuyển trạng thái đơn phải đúng thứ tự | 24 |
| `payment-events` | `orderId` | Consumer chính là `order-service`, ghép theo đơn | 12 |
| `inventory-events` | `sku` | Tồn kho của một SKU phải đúng thứ tự | 12 |
| `customer-events` | `customerId` | Hồ sơ khách | 6 |
| `clickstream` | null | Không cần thứ tự, cần batch to | 48 |
| `seller-order-events` | `orderId` | Ban đầu dùng `sellerId`, đổi vì partition nóng | 12 |

Bảng này nằm trong tài liệu kiến trúc và là một phần của review khi thêm topic. Wrapper publisher bắt buộc truyền key cho mọi topic trừ những topic có tên trong danh sách cho phép không key:

```java
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

public final class KeyedPublisher {
    private static final Set<String> KEYLESS_ALLOWED = Set.of("clickstream");
    private final KafkaTemplate<String, Object> template;

    public KeyedPublisher(KafkaTemplate<String, Object> template) { this.template = template; }

    public CompletableFuture<SendResult<String, Object>> publish(String topic, String key, Object event) {
        if (!KEYLESS_ALLOWED.contains(topic)) {
            Objects.requireNonNull(key, () -> "Topic " + topic + " bắt buộc có key");
        }
        return template.send(topic, key, event);
    }
}
```

### 4.2 Tính partition của một key khi điều tra

Khi điều tra một đơn, cần biết sự kiện của nó nằm ở partition nào để đọc đúng chỗ:

```java
import java.nio.charset.StandardCharsets;
import org.apache.kafka.common.utils.Utils;

public final class PartitionOf {
    public static int partitionFor(String key, int numPartitions) {
        byte[] bytes = key.getBytes(StandardCharsets.UTF_8);   // khớp StringSerializer
        return Utils.toPositive(Utils.murmur2(bytes)) % numPartitions;
    }

    public static void main(String[] args) {
        System.out.println(partitionFor("ORD-8800", 24));
    }
}
```

Rồi đọc partition đó, lọc theo key:

```bash
kafka-console-consumer.sh --bootstrap-server kafka-1:9092 --topic order-events \
  --partition 19 --offset earliest --property print.key=true --property print.offset=true \
  | grep 'ORD-8800'
```

Lưu ý: hàm chỉ đúng khi key được serialize bằng `StringSerializer` UTF-8 và producer là client Java dùng partitioner mặc định.

### 4.3 Guard phiên bản ở consumer

`search-indexer` cập nhật bảng đọc `order_view` trong PostgreSQL (dùng cho trang lịch sử đơn):

```java
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class OrderViewProjector {
    private final JdbcClient jdbc;

    OrderViewProjector(JdbcClient jdbc) { this.jdbc = jdbc; }

    @KafkaListener(topics = "order-events", groupId = "order-view")
    @Transactional
    void on(OrderStateChanged e) {
        int updated = jdbc.sql("""
                INSERT INTO order_view (order_id, status, total, version, updated_at)
                VALUES (:id, :status, :total, :version, now())
                ON CONFLICT (order_id) DO UPDATE
                   SET status = EXCLUDED.status, total = EXCLUDED.total,
                       version = EXCLUDED.version, updated_at = now()
                 WHERE order_view.version < EXCLUDED.version
                """)
            .param("id", e.orderId()).param("status", e.status().name())
            .param("total", e.total()).param("version", e.version())
            .update();
        if (updated == 0) {
            // sự kiện cũ hoặc trùng: bỏ qua có chủ đích, tăng metric để theo dõi
        }
    }
}
```

Điểm quyết định:

- Điều kiện `WHERE order_view.version < EXCLUDED.version` nằm **trong cùng câu lệnh**: không có khoảng hở giữa đọc và ghi, đúng cả khi hai consumer tạm thời cùng xử lý một đơn trong lúc rebalance.
- Sự kiện mang toàn bộ trạng thái cần cho bảng đọc (`status`, `total`), nên bỏ qua sự kiện cũ là an toàn.
- Metric số sự kiện bị bỏ qua: tăng đột biến sau khi tăng partition hoặc phát lại DLT là dấu hiệu bình thường; tăng âm ỉ là dấu hiệu producer có vấn đề thứ tự.

### 4.4 Phát hiện partition nóng

Lag theo partition (mục 4.3 bài [Offset và commit](kafka-offset-commit)) chỉ cho biết consumer tụt. Để biết **producer** dồn dữ liệu vào đâu, đo tốc độ tăng log-end offset theo partition:

```bash
kafka-get-offsets.sh --bootstrap-server kafka-1:9092 --topic seller-order-events > t0.txt
sleep 60
kafka-get-offsets.sh --bootstrap-server kafka-1:9092 --topic seller-order-events > t1.txt
paste -d: t0.txt t1.txt | awk -F: '{printf "partition %s: %d record/phút\n", $2, $6-$3}'
```

Kết quả có một partition 9.000 record/phút trong khi phần còn lại 300–500 là dấu hiệu key lệch. Tìm key gây lệch bằng cách đọc mẫu partition đó và đếm key:

```bash
kafka-console-consumer.sh --bootstrap-server kafka-1:9092 --topic seller-order-events \
  --partition 4 --max-messages 20000 --property print.key=true --property print.value=false \
  | sort | uniq -c | sort -rn | head
```

Ở production, dùng metric phía broker `kafka.log:type=Log,name=LogEndOffset,topic=...,partition=...` qua JMX exporter và vẽ tốc độ thay đổi theo partition.

### 4.5 Tăng partition mà không phá thứ tự

Ba cách, theo mức an toàn:

1. **Xả rồi tăng** (topic cho phép dừng ghi vài phút): dừng producer (hoặc chuyển sang ghi vào outbox), chờ mọi consumer group lag về 0, tăng partition, chờ producer nhận metadata mới (khởi động lại producer cho chắc), mở lại ghi. Vì không còn record cũ nào chưa xử lý, không có record mới nào vượt lên.
2. **Tăng kèm guard phiên bản**: tăng trực tiếp, chấp nhận vài phút lẫn lộn; consumer có guard phiên bản (mục 4.3) bỏ qua sự kiện cũ tới muộn. Cách ShopNow dùng cho `order-events` sau sự cố.
3. **Topic mới**: tạo `order-events-v2` với số partition mới, producer ghi sang topic mới từ một mốc, consumer đọc hết topic cũ rồi chuyển sang topic mới. An toàn nhất, tốn công nhất; hợp khi đồng thời đổi schema.

Lệnh tăng:

```bash
kafka-topics.sh --bootstrap-server kafka-1:9092 --alter --topic order-events --partitions 24
```

Điều cần nhớ: consumer group dùng giao thức cổ điển phát hiện partition mới khi làm mới metadata và rebalance; với `auto.offset.reset=latest`, record đầu tiên ghi vào partition mới **trước** khi group kịp nhận partition đó có thể bị bỏ qua. Consumer của topic nghiệp vụ nên dùng `earliest`.

### 4.6 Partitioner riêng cho người bán lớn

Trường hợp `seller-order-events` buộc phải giữ thứ tự theo người bán (consumer tính hạn mức tín dụng theo thứ tự), và biết trước danh sách người bán lớn:

```java
import java.util.Map;
import java.util.Set;
import org.apache.kafka.clients.producer.Partitioner;
import org.apache.kafka.common.Cluster;
import org.apache.kafka.common.utils.Utils;

public class LargeSellerPartitioner implements Partitioner {
    private Set<String> largeSellers = Set.of();

    @Override
    public void configure(Map<String, ?> configs) {
        Object v = configs.get("shopnow.large.sellers");
        if (v != null) largeSellers = Set.of(v.toString().split(","));
    }

    @Override
    public int partition(String topic, Object key, byte[] keyBytes,
                         Object value, byte[] valueBytes, Cluster cluster) {
        int n = cluster.partitionCountForTopic(topic);
        int dedicated = 4;                                   // partition 0..3 dành cho người bán lớn
        String seller = (String) key;
        int h = Utils.toPositive(Utils.murmur2(keyBytes));
        return largeSellers.contains(seller) ? h % dedicated : dedicated + h % (n - dedicated);
    }

    @Override public void close() {}
}
```

Điểm quyết định: người bán lớn có 4 partition riêng nên không chen lấn người bán nhỏ; mỗi người bán vẫn nằm trọn trong một partition nên thứ tự giữ nguyên. Cái giá: danh sách cấu hình phải đồng bộ giữa mọi producer, và đổi danh sách là đổi partition của người bán đó (cùng vấn đề như tăng partition). Chỉ dùng khi cách 1 (key mịn hơn) không được.

### 4.7 Kiểm thử thứ tự

Test tích hợp gửi 1.000 sự kiện cho 50 đơn với phiên bản tăng dần, xen kẽ ngẫu nhiên giữa các đơn, rồi khẳng định mỗi đơn có phiên bản cuối đúng và không có sự kiện nào bị bỏ qua vì "cũ":

```java
@Test
void projectionKeepsPerOrderOrder() {
    Map<String, Integer> lastVersion = new HashMap<>();
    Random rnd = new Random(42);
    for (int i = 0; i < 1000; i++) {
        String orderId = "ORD-" + rnd.nextInt(50);
        int v = lastVersion.merge(orderId, 1, Integer::sum);
        publisher.publish("order-events", orderId, new OrderStateChanged(orderId, Status.of(v), BigDecimal.TEN, v));
    }
    await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
        lastVersion.forEach((id, v) -> assertThat(viewRepo.versionOf(id)).isEqualTo(v)));
    assertThat(meters.counter("order_view.stale_skipped").count()).isZero();
}
```

Chạy test với `concurrency: 3` để chắc chắn song song giữa partition không ảnh hưởng thứ tự trong partition. Nếu ai đó đổi publisher sang gửi không key, metric `stale_skipped` khác 0 và test thất bại.

### 4.8 Sự kiện tới từ hai topic: không có thứ tự chung

`fulfillment-service` cần cả `OrderPlaced` (từ `order-events`) và `PaymentCompleted` (từ `payment-events`) trước khi xếp đơn vào kho. Dù cả hai topic cùng dùng key `orderId`, Kafka không có thứ tự nào **giữa** hai topic: `PaymentCompleted` có thể tới trước, nhất là khi consumer của `order-events` đang tụt lag.

Cách làm: consumer lưu từng mảnh vào một bảng trạng thái và chỉ hành động khi đủ điều kiện, bất kể mảnh nào tới trước.

```sql
CREATE TABLE fulfillment_readiness (
  order_id     varchar PRIMARY KEY,
  placed_at    timestamptz,
  paid_at      timestamptz,
  dispatched   boolean NOT NULL DEFAULT false
);
```

Mỗi listener `UPSERT` cột của mình rồi chạy cùng một câu lệnh "nhận việc": `UPDATE fulfillment_readiness SET dispatched = true WHERE order_id = :id AND placed_at IS NOT NULL AND paid_at IS NOT NULL AND NOT dispatched RETURNING order_id`. Câu lệnh trả về một dòng thì listener đó (và chỉ listener đó, nhờ điều kiện `NOT dispatched`) xếp đơn vào kho.

Điểm quyết định: không cố "chờ" sự kiện kia bằng cách sleep hay retry trong listener (sẽ chặn partition và gây rebalance); trạng thái nằm trong database nên đúng cả khi hai partition của hai topic do hai pod khác nhau xử lý. Cần thêm một job quét các dòng có một mảnh mà thiếu mảnh kia quá 30 phút để cảnh báo (thanh toán không có đơn, hoặc đơn chờ thanh toán quá lâu). Cách kiểm chứng: test gửi `PaymentCompleted` trước `OrderPlaced` và khẳng định đơn được xếp đúng một lần.

## 5. Bẫy thường gặp và sự cố

### 5.1 Tăng partition giữa giờ cao điểm

- **Triệu chứng:** ngay sau khi tăng `order-events` 12 → 24, trang lịch sử đơn hiển thị trạng thái sai cho hàng nghìn đơn; tự hết sau khoảng 15 phút nhưng dữ liệu sai còn lại.
- **Nguyên nhân gốc:** key đổi partition trong khi partition cũ còn lag lớn; sự kiện mới vượt sự kiện cũ (sơ đồ ở mục 3.3).
- **Khắc phục ngay:** phát lại trạng thái cuối của các đơn thay đổi trong cửa sổ sự cố (đọc từ database nguồn, phát sự kiện "snapshot").
- **Phòng ngừa:** chọn dư partition từ đầu; nếu phải tăng thì xả lag trước hoặc có guard phiên bản; không tăng partition như phản xạ khi lag cao.

### 5.2 Key bị null mà không ai biết

- **Triệu chứng:** đơn huỷ thỉnh thoảng hiện "đang giao"; không có thay đổi nào ở consumer.
- **Nguyên nhân gốc:** một đoạn code mới dùng `kafkaTemplate.send("order-events", event)` (quá tải không key).
- **Khắc phục ngay:** thêm key; phát lại trạng thái cuối cho đơn bị ảnh hưởng.
- **Phòng ngừa:** wrapper bắt buộc key (mục 4.1); consumer đếm record không key và cảnh báo.

### 5.3 Người bán lớn làm một partition tụt hàng giờ

- **Triệu chứng:** tổng lag của group không cao, nhưng đơn của một người bán xử lý chậm 3 giờ; partition 4 có lag gấp 50 lần các partition khác.
- **Nguyên nhân gốc:** key `sellerId`, một người bán chiếm 35% đơn.
- **Khắc phục ngay:** tăng tốc consumer của partition đó (xử lý song song theo `orderId` bên trong, nếu thứ tự giữa các đơn không cần).
- **Phòng ngừa:** xem lại đơn vị thứ tự thực sự cần; dùng `orderId`, salting, hoặc partitioner riêng (mục 4.6); cảnh báo theo lag lớn nhất của một partition.

### 5.4 Retry không chặn làm sự kiện đảo thứ tự

- **Triệu chứng:** sau khi chuyển sang `@RetryableTopic`, một số đơn có thanh toán bị ghi nhận rồi lại về "chờ thanh toán".
- **Nguyên nhân gốc:** `OrderPaid` lỗi tạm thời, chuyển sang topic retry chờ 30 giây; trong lúc đó `OrderPaymentPending` (sự kiện trước đó bị gửi lại muộn) và các sự kiện sau được xử lý; khi `OrderPaid` quay lại thì đã muộn, hoặc ngược lại.
- **Khắc phục ngay:** guard phiên bản ở consumer.
- **Phòng ngừa:** chỉ dùng retry không chặn cho topic không cần thứ tự theo key, hoặc khi consumer có guard phiên bản (bài [Xử lý lỗi](kafka-error-handling)).

### 5.5 Hai ngôn ngữ, hai partition cho cùng key

- **Triệu chứng:** sự kiện cập nhật tồn kho từ service Go và service Java cho cùng SKU bị xử lý lẫn lộn thứ tự.
- **Nguyên nhân gốc:** client Go dùng librdkafka với partitioner mặc định khác client Java.
- **Khắc phục ngay:** đặt `partitioner=murmur2_random` ở librdkafka.
- **Phòng ngừa:** test hợp đồng kiểm tra cùng key cho cùng partition giữa các client; ghi rõ partitioner trong tài liệu topic.

:::pitfall Nghĩ rằng một topic một partition là "giải pháp thứ tự"
Một partition giữ thứ tự toàn cục nhưng giới hạn mỗi group ở một consumer, thông lượng ở một broker leader, và mọi sự cố ở partition đó là sự cố toàn hệ thống. Gần như không nghiệp vụ nào cần thứ tự toàn cục; hãy tìm đơn vị thứ tự thật (đơn hàng, tài khoản) và dùng nó làm key.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Lựa chọn key | Thứ tự | Phân bố | Rủi ro |
|---|---|---|---|
| null | Không | Đều, batch to | Đảo thứ tự nếu cần thứ tự |
| Id aggregate (`orderId`) | Theo thực thể | Đều nếu nhiều thực thể | Ít |
| Id thô (`sellerId`, `tenantId`) | Theo nhóm lớn | Lệch theo kích thước nhóm | Partition nóng |
| Salting `id#bucket` | Theo thực thể con | Đều hơn | Phức tạp, mất thứ tự giữa bucket |
| Một partition | Toàn cục | Không song song | Nút cổ chai |

| Cách tăng partition | Thứ tự | Gián đoạn | Công sức |
|---|---|---|---|
| Tăng trực tiếp | Lẫn lộn vài phút | Không | Thấp |
| Xả lag rồi tăng | Giữ | Dừng ghi ngắn | Trung bình |
| Tăng + guard phiên bản | Đúng kết quả cuối | Không | Trung bình |
| Topic mới | Giữ | Chuyển đổi có kế hoạch | Cao |

## 7. Góc phỏng vấn

:::interview "Kafka đảm bảo thứ tự message thế nào? Điều gì làm hỏng thứ tự?"
Kafka chỉ đảm bảo thứ tự trong một partition: record cùng key vào cùng partition qua `murmur2(key) % số partition`, được ghi và đọc theo offset. Chuỗi đầy đủ cần producer giữ thứ tự (idempotence với tối đa 5 in-flight), cùng partition, và consumer xử lý tuần tự mỗi partition. Hỏng khi: không có key, tăng số partition (key đổi chỗ trong khi partition cũ còn lag), retry không idempotence, retry không chặn ở consumer, xử lý song song trong consumer, nhiều producer cùng key, phát lại từ DLT, client khác ngôn ngữ dùng hàm hash khác. Bảo vệ: chọn key là id aggregate, chọn dư partition, guard phiên bản ở consumer.
:::

:::interview "Chọn partition key và số partition thế nào? Hot partition xử lý ra sao?"
Key là đơn vị nhỏ nhất cần giữ thứ tự, thường là id aggregate như `orderId`; không cần thứ tự thì để null. Số partition ≥ số consumer tối đa cần cho group đông nhất, đủ thông lượng, dư cho 1–2 năm vì không giảm được và tăng thì phá thứ tự; không quá nhiều vì tốn tài nguyên và làm failover chậm. Hot partition do key lệch: đo tốc độ ghi theo partition, tìm key lớn, rồi chọn key mịn hơn, salting có kiểm soát, partitioner riêng cho key lớn, hoặc xử lý song song theo key con trong consumer. Thêm consumer không giải quyết được hot partition.
:::

## Key takeaways

- Thứ tự là chuỗi ba mắt xích: producer, partition (cùng key), consumer tuần tự; đứt một mắt là mất, không có lỗi nào báo.
- Key là đơn vị nhỏ nhất cần giữ thứ tự, thường là id aggregate; không cần thứ tự thì để null.
- Tăng partition đổi vị trí key; xả lag trước, dùng guard phiên bản, hoặc tạo topic mới.
- Theo dõi tốc độ ghi và lag theo từng partition để phát hiện key lệch.
- Consumer cập nhật trạng thái nên có guard phiên bản trong cùng câu lệnh ghi.
