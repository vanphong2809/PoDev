---
id: art-system-design-id-generation
slug: system-design-id-generation
title: "Sinh ID trong hệ phân tán: auto-increment, UUIDv7, Snowflake và cấp phát theo dải"
summary: "Chọn cách sinh id cho hệ nhiều node: yêu cầu duy nhất, sắp theo thời gian, độ dài, không phối hợp; so sánh auto-increment, UUIDv4, UUIDv7, Snowflake, cấp phát theo dải; đồng hồ chạy lùi và cấp worker id."
topic: system-design
subtopic: "Core"
level: intermediate
readTimeMin: 18
tags: [id-generation, uuid, uuidv7, snowflake, segment-allocation, clock-skew, sharding]
updatedAt: 2026-11-22
relatedQuestions: [q-system-design-37]
relatedArticles: [system-design-api-design, database-partitioning-sharding, system-design-consistent-hashing, system-design-probabilistic-structures, system-design-consensus-leader-election]
---

Một database duy nhất sinh id rất dễ: cột tự tăng, xong. Khi đơn hàng được tạo ở 30 instance và ghi vào 8 shard, câu hỏi "id tiếp theo là gì" trở thành bài toán phân tán: ai cấp số, làm sao không trùng, có cần tăng dần không, và chuyện gì xảy ra khi đồng hồ một máy chạy lùi một giây. Bài này so sánh các cách sinh id phổ biến theo đúng những tiêu chí đó, và chỉ ra các bẫy chỉ lộ ra trên production.

## 1. Tổng quan: id cần thoả những gì

Phần này liệt kê các yêu cầu, vì mỗi cách sinh id là một cách đánh đổi giữa chúng; không có cách nào thắng ở mọi tiêu chí.

### 1.1 Tình huống

ShopNow tách bảng `orders` thành 8 shard theo `customer_id` (xem bài [Partitioning và sharding](database-partitioning-sharding)). Cột `BIGSERIAL` của mỗi shard tự đếm từ 1, nên shard 1 và shard 2 đều có đơn số 1001. Báo cáo gộp dữ liệu, sự kiện gửi sang Kafka, link `shopnow.vn/orders/1001` đều mập mờ. Đội cần một cách sinh id **duy nhất toàn hệ thống** mà không biến một database thành điểm nghẽn mỗi lần tạo đơn.

### 1.2 Bảy tiêu chí

| Tiêu chí | Câu hỏi | Vì sao quan trọng |
|---|---|---|
| Duy nhất | Có bao giờ trùng không? | Trùng id là hỏng dữ liệu, thường không phát hiện ngay |
| Không phối hợp | Có phải hỏi một nơi trung tâm mỗi lần sinh? | Nơi trung tâm là điểm nghẽn và điểm lỗi |
| Sắp theo thời gian | Id sinh sau có lớn hơn id sinh trước (gần đúng)? | Index B-Tree ghi vào cuối thay vì chèn ngẫu nhiên; phân trang và sắp xếp rẻ |
| Kích thước | 64 bit hay 128 bit? | Khoá chính xuất hiện trong mọi index và khoá ngoại |
| Khó đoán | Biết id này có đoán được id khác? | Lộ số lượng đơn mỗi ngày, mở đường dò tài nguyên |
| Sinh offline | Client hay mobile tự sinh được trước khi gửi? | Tạo dữ liệu khi mất mạng, idempotency tự nhiên |
| Dễ vận hành | Cần cấu hình gì cho mỗi node? | Cấp mã máy cho pod Kubernetes tạo/xoá liên tục không hề đơn giản |

Ví dụ thực tế: Twitter công bố **Snowflake** năm 2010 khi chuyển khỏi MySQL và cần id 64 bit sắp theo thời gian; Instagram (2012) sinh id 64 bit ngay trong PostgreSQL bằng hàm PL/pgSQL kết hợp thời gian, mã shard và sequence; RFC 9562 (2024) chuẩn hoá **UUIDv7** để có UUID sắp theo thời gian.

### 1.3 Bài viết đi qua những gì

Mục 2 giải thích vì sao id ngẫu nhiên làm chậm index. Mục 3 đi qua năm cách sinh id. Mục 4 có code Snowflake xử lý đồng hồ chạy lùi và cấp worker id. Mục 5–6 là bẫy và bảng chọn. Đọc xong bạn chọn được cách sinh id cho một hệ thống cụ thể và giải thích được cái giá của lựa chọn đó.

## 2. Vì sao "sắp theo thời gian" quan trọng

Phần này giải thích một hiện tượng hay bị bỏ qua: cùng là id duy nhất, nhưng id ngẫu nhiên có thể làm insert chậm hẳn trên bảng lớn.

Khoá chính trong PostgreSQL hay MySQL InnoDB được lưu trong một **B-Tree**: các trang (page) dữ liệu sắp theo khoá. Khi khoá mới luôn lớn hơn khoá cũ (tự tăng, sắp theo thời gian), mọi insert rơi vào **trang cuối cùng**; trang đó nằm sẵn trong bộ nhớ, đầy thì mở trang mới.

```text
 Khoá tăng dần:   [1..100][101..200][201..300][301..  ]  <- mọi insert ghi vào đây
                  (các trang cũ không bị đụng tới, nằm yên trên đĩa)

 Khoá ngẫu nhiên: [a1..c7][c8..f2][f3..k9][...]
                     ^       ^        ^        <- insert rơi vào bất kỳ trang nào
                  trang phải đọc lên bộ nhớ, đầy thì tách đôi (page split)
```

Với UUIDv4 (128 bit ngẫu nhiên), insert rơi vào trang bất kỳ. Khi bảng lớn hơn bộ nhớ đệm, mỗi insert có thể phải đọc một trang từ đĩa; trang đầy bị **tách đôi** (*page split*) làm index phình to và phân mảnh. Trên InnoDB, nơi dữ liệu dòng nằm ngay trong index khoá chính (*clustered index*), hiệu ứng càng rõ. Đây là lý do chính khiến UUIDv7 và Snowflake được ưa chuộng hơn UUIDv4 làm khoá chính.

Lưu ý "sắp theo thời gian" ở hệ nhiều node chỉ là **gần đúng** (*k-sorted*): hai id sinh trên hai máy trong cùng mili giây không có thứ tự đáng tin, và đồng hồ các máy lệch nhau vài mili giây. Đừng dùng id để suy ra thứ tự nhân quả giữa hai sự kiện ở hai máy.

## 3. Năm cách sinh id

Phần này đi qua từng cách theo thứ tự từ đơn giản tới phân tán hoàn toàn, mỗi cách kèm cấu trúc và giới hạn.

### 3.1 Auto-increment của database

Cột `IDENTITY`/`BIGSERIAL` (PostgreSQL) hay `AUTO_INCREMENT` (MySQL). Duy nhất, tăng dần, 64 bit, không tốn công. Hạn chế: chỉ duy nhất **trong một database**, ứng dụng không biết id trước khi insert, và id liên tiếp lộ quy mô kinh doanh (đặt hai đơn cách nhau một ngày, hiệu hai id là số đơn mỗi ngày của bạn).

Biến thể cho nhiều database: mỗi node đếm với bước nhảy khác nhau (MySQL `auto_increment_increment = 8`, `auto_increment_offset = 1..8`), node 1 sinh 1, 9, 17..., node 2 sinh 2, 10, 18... Cách này cứng nhắc: thêm node thứ 9 phải đổi bước nhảy của mọi node.

### 3.2 UUIDv4

128 bit, trong đó 122 bit ngẫu nhiên. Sinh ở bất kỳ đâu, kể cả trên mobile, không cần phối hợp. Xác suất trùng nhỏ tới mức bỏ qua được: cần sinh khoảng 2,7 × 10^18 UUID mới có 50% khả năng xuất hiện một cặp trùng. Hạn chế là hai điều ở mục 2: ngẫu nhiên làm index chậm, và 16 byte gấp đôi `BIGINT` trong mọi index, mọi khoá ngoại. Trong Java, `UUID.randomUUID()` sinh UUIDv4.

### 3.3 UUIDv7

**UUIDv7** (RFC 9562, tháng 5/2024) giữ định dạng UUID 128 bit quen thuộc nhưng đặt thời gian lên đầu:

```text
 | 48 bit: Unix time (ms) | 4 bit ver=7 | 12 bit rand_a | 2 bit var | 62 bit rand_b |
   ^ sắp theo thời gian      ^ phần còn lại ngẫu nhiên (hoặc một phần làm bộ đếm)
```

Vì 48 bit đầu là thời gian, UUIDv7 tăng dần theo mili giây và chèn vào cuối B-Tree như id tự tăng, trong khi vẫn sinh độc lập ở mọi nơi. RFC cho phép dùng một phần bit ngẫu nhiên làm **bộ đếm** để các UUID sinh trong cùng mili giây trên cùng một máy vẫn tăng dần. PostgreSQL 18 có hàm `uuidv7()` sẵn; với phiên bản cũ hơn hoặc trong Java, dùng thư viện (ví dụ `java-uuid-generator` của FasterXML có `Generators.timeBasedEpochGenerator()`) vì JDK 21 chưa có hàm sinh UUIDv7.

Hạn chế: vẫn 16 byte, và thời gian tạo lộ ra trong id (ai có id cũng đọc được thời điểm tạo). Với đa số hệ thống mới, UUIDv7 là **lựa chọn mặc định hợp lý** khi không có lý do cần 64 bit.

### 3.4 Snowflake

**Snowflake** gói id vào 64 bit, vừa một `BIGINT`:

```text
 | 1 bit | 41 bit: ms kể từ epoch riêng | 10 bit: worker id | 12 bit: sequence |
   =0      ~69 năm                          1.024 worker      4.096 id/ms/worker
```

- **41 bit thời gian** tính bằng mili giây kể từ một mốc (*epoch*) tự chọn, ví dụ 2026-01-01; 2^41 ms ≈ 69,7 năm.
- **10 bit worker id**: mỗi tiến trình sinh id phải có một số riêng từ 0 tới 1.023. Đây là phần khó vận hành nhất.
- **12 bit sequence**: đếm từ 0 tới 4.095 trong cùng một mili giây; hết số thì chờ sang mili giây sau. Trần lý thuyết là khoảng 4 triệu id mỗi giây cho mỗi worker.

Có thể chia lại số bit cho hợp nhu cầu: ít worker hơn thì thêm bit sequence, hoặc dùng vài bit worker làm mã shard để id tự cho biết dữ liệu nằm ở shard nào (cách của Instagram). Snowflake sinh tại chỗ, không gọi mạng, nhanh cỡ vài chục nano giây, nhưng phụ thuộc vào **đồng hồ** và vào việc **cấp worker id không trùng**; mục 4 xử lý cả hai.

### 3.5 Cấp phát theo dải (segment)

Thay vì xin từng id, mỗi instance xin một **dải** id từ database rồi tự phát trong bộ nhớ. Một bảng nhỏ giữ con số lớn nhất đã cấp:

```text
 Bảng id_segment:  biz_tag='order'  max_id=2_000_000  step=10_000

 Instance A: UPDATE ... SET max_id = max_id + step RETURNING max_id
             -> nhận 2_010_000, tự phát 2_000_001 .. 2_010_000
 Instance B: cùng câu lệnh -> nhận 2_020_000, phát 2_010_001 .. 2_020_000
```

Database chỉ bị gọi một lần cho mỗi 10.000 id. Để không khựng khi hết dải, instance **xin trước dải tiếp theo** khi dải hiện tại dùng tới khoảng 10–20% cuối (kỹ thuật *double buffer*). Meituan công bố dịch vụ **Leaf** (2017) dùng đúng cách này bên cạnh chế độ kiểu Snowflake.

Ưu điểm: id 64 bit, tăng dần trong từng instance, không phụ thuộc đồng hồ. Hạn chế: id **không** tăng dần toàn cục (instance A đang phát 2.000.500 trong khi B phát 2.015.000), id bị "thủng" khi instance khởi động lại và bỏ dải đang dùng dở, và bảng `id_segment` phải sẵn sàng cao (dù dải đệm cho phép chịu được database ngừng vài phút).

Biến thể đơn giản nhất của nhóm này là **ticket server**: một database chuyên trả về số tự tăng, Flickr dùng hai máy, một máy phát số lẻ và một máy phát số chẵn. Đơn giản nhưng mỗi id là một lượt gọi mạng.

### 3.6 Bảng so sánh

| | Auto-increment | UUIDv4 | UUIDv7 | Snowflake | Dải (segment) |
|---|---|---|---|---|---|
| Kích thước | 64 bit | 128 bit | 128 bit | 64 bit | 64 bit |
| Phối hợp | Mỗi insert | Không | Không | Cấp worker id | Mỗi dải |
| Sắp theo thời gian | Có (một DB) | Không | Gần đúng | Gần đúng | Từng instance |
| Phụ thuộc đồng hồ | Không | Không | Ít | **Nhiều** | Không |
| Lộ thông tin | Số lượng | Không | Thời gian tạo | Thời gian, worker | Số lượng |
| Sinh ở client | Không | Có | Có | Không nên | Không |

## 4. Cài đặt Snowflake đúng

Phần này đi vào hai điểm làm Snowflake hỏng trên production: đồng hồ chạy lùi và hai tiến trình dùng chung worker id.

### 4.1 Bộ sinh id xử lý đồng hồ chạy lùi

Đồng hồ máy chủ có thể **lùi lại**: dịch vụ NTP chỉnh giờ, máy ảo bị di chuyển sang host khác, giây nhuận. Nếu đồng hồ lùi 5 ms trong khi sequence đã reset, bộ sinh sẽ phát lại đúng những id đã phát 5 ms trước. Code dưới đây giữ `lastTimestamp` và phản ứng theo mức lùi: lùi ít thì chờ, lùi nhiều thì từ chối sinh để không bao giờ trùng.

```java
public final class SnowflakeIdGenerator {
    private static final long EPOCH = 1767225600000L;       // 2026-01-01T00:00:00Z
    private static final int WORKER_BITS = 10, SEQUENCE_BITS = 12;
    private static final long MAX_SEQUENCE = (1L << SEQUENCE_BITS) - 1;
    private static final long MAX_BACKWARD_WAIT_MS = 10;

    private final long workerId;
    private long lastTimestamp = -1L;
    private long sequence = 0L;

    public SnowflakeIdGenerator(long workerId) {
        if (workerId < 0 || workerId >= (1L << WORKER_BITS)) throw new IllegalArgumentException("workerId");
        this.workerId = workerId;
    }

    public synchronized long nextId() {
        long now = System.currentTimeMillis();
        if (now < lastTimestamp) {                            // đồng hồ chạy lùi
            long drift = lastTimestamp - now;
            if (drift > MAX_BACKWARD_WAIT_MS)                  // lùi nhiều: dừng hẳn, báo động
                throw new IllegalStateException("Clock moved backwards by " + drift + " ms");
            now = waitUntil(lastTimestamp);                    // lùi ít: chờ cho tới mốc cũ
        }
        if (now == lastTimestamp) {
            sequence = (sequence + 1) & MAX_SEQUENCE;
            if (sequence == 0) now = waitUntil(lastTimestamp + 1);   // hết 4.096 số trong ms này
        } else {
            sequence = 0;
        }
        lastTimestamp = now;
        return ((now - EPOCH) << (WORKER_BITS + SEQUENCE_BITS)) | (workerId << SEQUENCE_BITS) | sequence;
    }

    private long waitUntil(long target) {
        long now = System.currentTimeMillis();
        while (now < target) { Thread.onSpinWait(); now = System.currentTimeMillis(); }
        return now;
    }
}
```

Để ý ba chi tiết. `synchronized` đủ dùng vì thân hàm chỉ vài phép tính; một tiến trình hiếm khi cần hơn vài triệu id mỗi giây. Ném exception khi lùi nhiều nghe có vẻ khắt khe, nhưng tạo đơn thất bại vài giây vẫn tốt hơn hai đơn trùng id. Cuối cùng, `lastTimestamp` chỉ nằm trong bộ nhớ: nếu tiến trình **khởi động lại** trong lúc đồng hồ đang lùi, nó không biết mình từng ở mốc nào. Cách phòng: định kỳ lưu mốc thời gian lớn nhất đã dùng cùng với worker id (xem 4.2) và từ chối khởi động nếu đồng hồ hiện tại nhỏ hơn mốc đó.

### 4.2 Cấp worker id cho pod tạo và xoá liên tục

Trên máy chủ cố định, worker id có thể ghi vào cấu hình. Trên Kubernetes, pod sinh ra và mất đi liên tục; cấu hình tĩnh không dùng được. Cách phổ biến là **thuê** (lease) worker id từ một kho dùng chung:

1. Khi khởi động, instance tìm một worker id còn trống trong bảng `worker_lease` và giành nó bằng câu `UPDATE` có điều kiện (lease đã hết hạn).
2. Instance gia hạn lease định kỳ (ví dụ mỗi 10 giây, lease 60 giây).
3. Nếu không gia hạn được trước khi lease hết hạn (mất kết nối database, GC dừng lâu), instance **ngừng sinh id** cho tới khi giành lại được.
4. Instance khác chỉ được giành một worker id sau khi lease cũ hết hạn **cộng thêm khoảng đệm** lớn hơn độ lệch đồng hồ.

Câu SQL giành lease dưới đây đảm bảo hai instance không cùng thắng một worker id, vì PostgreSQL khoá dòng khi `UPDATE`:

```sql
UPDATE worker_lease
SET    owner = :instanceId,
       expires_at = now() + interval '60 seconds'
WHERE  worker_id = (
         SELECT worker_id FROM worker_lease
         WHERE  expires_at < now() - interval '10 seconds'   -- hết hạn + khoảng đệm
         ORDER  BY worker_id
         LIMIT  1
         FOR UPDATE SKIP LOCKED)
RETURNING worker_id;
```

`FOR UPDATE SKIP LOCKED` cho phép nhiều instance khởi động đồng thời mà không chờ nhau: mỗi instance bỏ qua dòng đang bị instance khác giành. Có thể dùng ZooKeeper (node tạm theo phiên kết nối) hoặc etcd thay cho bảng; bài [Consensus và bầu leader](system-design-consensus-leader-election) giải thích vì sao lease cần khoảng đệm và vì sao "hết hạn" phụ thuộc vào đồng hồ.

:::tip Worker id từ tên pod của StatefulSet
Nếu service chạy bằng StatefulSet, tên pod có số thứ tự ổn định (`order-0`, `order-1`...). Lấy số đó làm worker id là cách rẻ nhất, với điều kiện một số chỉ thuộc về đúng một pod tại một thời điểm và bạn không chạy hai cụm cùng tên ở hai region.
:::

## 5. Bẫy thường gặp

Phần này gom những lỗi về id thường chỉ lộ ra khi đã có dữ liệu thật.

### 5.1 Id 64 bit bị làm tròn ở trình duyệt

- **Triệu chứng:** frontend gọi `GET /orders/7395812345678901249` nhận 404; id trong JSON hiển thị khác id trong database ở vài chữ số cuối.
- **Nguyên nhân:** JSON trả id dạng số; JavaScript lưu số bằng dấu phẩy động 64 bit, chỉ chính xác tới 2^53 − 1 ≈ 9 × 10^15, trong khi id Snowflake thường lớn hơn.
- **Cách phát hiện:** test end-to-end với id lớn hơn 2^53; tìm trong log các request 404 có id gần giống id thật.
- **Cách sửa:** serialize id thành chuỗi trong API (Jackson: `@JsonSerialize(using = ToStringSerializer.class)` hoặc cấu hình toàn cục cho `Long`). Xem thêm bài [Thiết kế API](system-design-api-design).

### 5.2 Hai instance cùng worker id

- **Triệu chứng:** lỗi vi phạm khoá chính lác đác, khó tái hiện; hoặc tệ hơn, ở bảng không có ràng buộc unique, hai bản ghi khác nhau cùng id.
- **Nguyên nhân:** sao chép cấu hình worker id giữa hai môi trường, deploy blue-green chạy song song hai bản cùng cấu hình, hoặc lease hết hạn trong lúc instance cũ vẫn đang sinh id (GC dừng 70 giây).
- **Cách phát hiện:** giải mã worker id từ các id bị trùng; gắn metric "worker id đang dùng" theo instance và cảnh báo khi hai instance báo cùng số.
- **Cách sửa:** lease có gia hạn và tự ngừng khi mất lease; luôn có ràng buộc unique ở database như lưới an toàn cuối cùng.

### 5.3 Dùng id tự tăng làm id công khai

- **Triệu chứng:** đối thủ đếm được số đơn mỗi ngày bằng cách đặt hai đơn; kẻ tấn công thử `GET /invoices/1001`, `1002`... và tải được hoá đơn của người khác.
- **Nguyên nhân:** id đoán được, cộng với lỗi phân quyền ở API (*IDOR*: truy cập tài nguyên chỉ bằng cách đổi id).
- **Cách sửa:** phân quyền trên từng tài nguyên là bắt buộc dù id có khó đoán; id công khai dùng UUID hoặc một id riêng ngẫu nhiên, id nội bộ vẫn có thể là số tự tăng.

### 5.4 Coi id là thứ tự sự kiện

Sắp xếp sự kiện của hai service theo id Snowflake để dựng lại "chuyện gì xảy ra trước" sẽ sai khi đồng hồ lệch vài mili giây hoặc id đến từ dải cấp phát. Thứ tự đáng tin cần một nguồn duy nhất (sequence trong một partition Kafka, version của một aggregate), không phải id sinh phân tán.

## 6. Chọn cách nào

Phần này gói lại thành một cây quyết định; trong phỏng vấn, nói được vì sao không chọn các phương án còn lại quan trọng hơn chọn đúng tên.

```text
 Chỉ một database, id không lộ ra ngoài?      -> auto-increment
 Client/mobile cần tự sinh id trước khi gửi?  -> UUIDv7 (hoặc v4 nếu không muốn lộ thời gian)
 Cần id 64 bit (khoá chính rất nhiều, Kafka key,
   tương thích hệ cũ dùng BIGINT)?
        có đồng hồ ổn định, cấp được worker id  -> Snowflake
        muốn tránh phụ thuộc đồng hồ           -> cấp phát theo dải
 Còn lại                                       -> UUIDv7
```

Một kiến trúc hay gặp kết hợp hai loại: **id nội bộ** 64 bit (Snowflake hoặc tự tăng) làm khoá chính và khoá ngoại để index gọn, và **id công khai** (UUID hoặc chuỗi ngẫu nhiên có tiền tố như `ord_8f3k2`) dùng trong URL và API.

## 7. Góc phỏng vấn

Câu hỏi sinh id xuất hiện độc lập ("thiết kế dịch vụ sinh id duy nhất") hoặc như một phần của bài lớn (URL shortener, đơn hàng nhiều shard).

:::interview "Thiết kế bộ sinh id duy nhất cho hệ thống có hàng trăm instance"
**Trả lời tốt:** Hỏi lại yêu cầu trước: cần 64 hay 128 bit, có cần sắp theo thời gian, có cần khó đoán, tốc độ sinh bao nhiêu. Nêu các phương án và đánh đổi (UUIDv4 chậm index, UUIDv7 128 bit, Snowflake phụ thuộc đồng hồ và worker id, dải cấp phát không tăng dần toàn cục). Nếu chọn Snowflake, phải tự nói ra hai rủi ro: đồng hồ chạy lùi (chờ nếu lùi ít, từ chối nếu lùi nhiều, lưu mốc lớn nhất) và cấp worker id (lease có gia hạn, ngừng sinh khi mất lease). Kết thúc bằng lưới an toàn: ràng buộc unique ở database và id dạng chuỗi ở API.

**Bị trừ điểm:** đề xuất một service trung tâm cấp từng id qua mạng mà không thấy đó là điểm nghẽn; chọn UUIDv4 làm khoá chính bảng tỉ dòng mà không biết hệ quả với index; không biết Snowflake hỏng khi đồng hồ lùi.
:::

## Key takeaways

- Sinh id là đánh đổi giữa duy nhất, không phối hợp, sắp theo thời gian, kích thước, khó đoán và dễ vận hành.
- Id ngẫu nhiên (UUIDv4) làm insert rơi khắp B-Tree, gây page split; id sắp theo thời gian ghi vào cuối index.
- UUIDv7 (RFC 9562) là mặc định hợp lý cho hệ mới; Snowflake khi cần 64 bit; cấp phát theo dải khi muốn tránh phụ thuộc đồng hồ.
- Snowflake phải xử lý đồng hồ chạy lùi và cấp worker id bằng lease; mất lease thì ngừng sinh.
- Gửi id 64 bit dạng chuỗi trong JSON, giữ ràng buộc unique ở database, và không suy thứ tự nhân quả từ id phân tán.
