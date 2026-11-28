---
id: art-system-design-probabilistic-structures
slug: system-design-probabilistic-structures
title: "Cấu trúc dữ liệu xác suất: Bloom filter, HyperLogLog, Count-Min Sketch"
summary: "Đổi một chút chính xác lấy bộ nhớ nhỏ hơn hàng nghìn lần: Bloom filter kiểm tra thành viên, HyperLogLog đếm phần tử khác nhau, Count-Min Sketch đếm tần suất và top-K; cách chọn kích thước và gộp giữa nhiều node."
topic: system-design
subtopic: "Core"
level: intermediate
readTimeMin: 20
tags: [bloom-filter, hyperloglog, count-min-sketch, top-k, cardinality, probabilistic, redis]
updatedAt: 2026-11-22
relatedQuestions: [q-system-design-38]
relatedArticles: [system-design-id-generation, redis-caching-patterns, redis-data-structures, system-design-news-feed, system-design-bloom-filter]
---

Đếm chính xác số người xem khác nhau của hai triệu trang sản phẩm mỗi ngày nghe như một câu `COUNT(DISTINCT)`, cho tới khi bạn tính ra cần hàng chục GB bộ nhớ chỉ để nhớ "ai đã xem trang nào". Rất nhiều câu hỏi trong hệ thống lớn không cần đáp án chính xác tới từng đơn vị: "khoảng 1,2 triệu người" là đủ, "chắc chắn chưa xem" là đủ. Bài này giới thiệu ba cấu trúc dữ liệu đổi một sai số nhỏ, có kiểm soát, lấy bộ nhớ nhỏ hơn hàng nghìn lần, và cách dùng chúng khi dữ liệu đến từ hàng chục instance.

## 1. Tổng quan: đổi chính xác lấy bộ nhớ

Phần này nêu ba bài toán cụ thể và cho thấy vì sao cách làm chính xác không chịu nổi ở quy mô lớn.

### 1.1 Ba bài toán của ShopNow

1. **Đếm khách xem khác nhau** (*unique visitors*) cho từng trang sản phẩm mỗi ngày, để xếp hạng sản phẩm được quan tâm. Hai triệu sản phẩm, 20 triệu lượt xem mỗi ngày.
2. **Không gợi ý lại sản phẩm khách đã xem**: trang chủ cá nhân hoá cần loại bỏ những sản phẩm mỗi khách đã thấy trong 30 ngày.
3. **Từ khoá tìm kiếm thịnh hành** trong 5 phút gần nhất, từ hàng triệu lượt tìm mỗi giờ, với hàng chục instance search service cùng nhận request.

Cách làm chính xác cho bài 1 là giữ một tập hợp id khách cho mỗi sản phẩm. Giả sử trung bình mỗi sản phẩm có 5.000 khách khác nhau mỗi ngày, mỗi id 8 byte, cộng chi phí cấu trúc dữ liệu: 2 triệu × 5.000 × khoảng 50 byte ≈ **500 GB mỗi ngày** (số liệu minh hoạ). Bài 3 làm chính xác thì phải giữ bộ đếm cho mọi từ khoá từng xuất hiện, gồm cả hàng triệu từ khoá chỉ xuất hiện một lần.

### 1.2 Cấu trúc dữ liệu xác suất là gì

**Cấu trúc dữ liệu xác suất** (*probabilistic data structure*, hay *sketch*) lưu một bản tóm tắt nén của dữ liệu, dùng hàm băm để trả lời một loại câu hỏi với **sai số có giới hạn biết trước**, đổi lại bộ nhớ cố định hoặc tăng rất chậm theo lượng dữ liệu.

Hình dung một người gác cổng sự kiện. Cách chính xác là ghi tên từng người vào sổ. Cách "xác suất" là người gác chỉ nhớ vài đặc điểm nhanh (áo màu gì, đội mũ không): hỏi "anh này vào chưa?", nếu chưa thấy ai có đúng tổ hợp đặc điểm đó thì **chắc chắn chưa vào**; nếu đã thấy thì **có thể đã vào** (cũng có thể là người khác trông giống). Phép so sánh đúng ở chỗ câu trả lời "không" luôn đáng tin còn "có" thì có thể nhầm; nó không diễn tả được phần toán học quyết định tỉ lệ nhầm.

### 1.3 Ba công cụ cho ba câu hỏi

| Câu hỏi | Công cụ | Sai số kiểu gì | Bộ nhớ (minh hoạ) |
|---|---|---|---|
| "X có trong tập không?" | **Bloom filter** | Có thể nói "có" nhầm, không bao giờ nói "không" nhầm | 10 triệu phần tử, 1% nhầm: khoảng 12 MB |
| "Có bao nhiêu phần tử khác nhau?" | **HyperLogLog** | Sai số tương đối khoảng 0,81% | 12 KB cho bất kỳ số lượng nào |
| "X xuất hiện bao nhiêu lần? Top-K là gì?" | **Count-Min Sketch** (+ heap) | Chỉ đếm dư, không đếm thiếu | Vài chục KB |

### 1.4 Khi nào không dùng

- Khi kết quả liên quan tới **tiền, quyền truy cập, pháp lý**: số dư, tồn kho, "người dùng đã thanh toán chưa". Sai một lần cũng không chấp nhận được.
- Khi dữ liệu **nhỏ**: một `HashSet` vài trăm nghìn phần tử chỉ tốn vài chục MB và chính xác tuyệt đối; thêm sai số là phức tạp không cần thiết.
- Khi cần **liệt kê lại** phần tử (ai đã xem?): sketch không lưu phần tử, chỉ trả lời câu hỏi tóm tắt.

Đọc xong bài, bạn chọn được cấu trúc phù hợp cho từng câu hỏi, tính được kích thước từ tỉ lệ sai số mong muốn, và thiết kế được việc đếm trên nhiều instance rồi gộp kết quả.

## 2. Thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| **False positive** | Trả lời "có" trong khi thực tế "không" | Bloom filter nói đã xem, thực ra chưa |
| **False negative** | Trả lời "không" trong khi thực tế "có" | Bloom filter chuẩn không bao giờ mắc |
| **Cardinality** | Số phần tử khác nhau trong một tập | 1,2 triệu khách khác nhau |
| **Hàm băm độc lập** | Nhiều hàm băm cho ra vị trí "như ngẫu nhiên" và không liên quan nhau | Thường sinh từ 2 giá trị băm: `h1 + i·h2` |
| **Heavy hitter** | Phần tử xuất hiện nhiều hơn một ngưỡng tỉ lệ | Từ khoá chiếm hơn 0,1% lượt tìm |
| **Mergeable** | Hai sketch cùng cấu hình gộp được thành sketch của hợp hai tập dữ liệu | Gộp HLL của 20 instance |
| **Standard error** | Độ lệch chuẩn tương đối của ước lượng | 0,81% với HLL 16.384 thanh ghi |

## 3. Bloom filter: "chắc chắn không" hoặc "có thể có"

Phần này giải thích cơ chế, cách chọn kích thước và giới hạn quan trọng nhất của Bloom filter.

### 3.1 Cơ chế

Bloom filter là một **mảng m bit**, ban đầu toàn 0, cùng **k hàm băm**.

1. **Thêm** phần tử x: tính k giá trị băm, mỗi giá trị chỉ tới một vị trí trong mảng, bật k bit đó lên 1.
2. **Kiểm tra** y: tính k vị trí. Nếu có **bất kỳ** bit nào bằng 0, y chắc chắn chưa từng được thêm. Nếu **tất cả** bằng 1, y có thể đã được thêm, hoặc các bit đó tình cờ bị những phần tử khác bật.

```text
 m = 16 bit, k = 3
 thêm "p-101": h1=2  h2=7  h3=11
 thêm "p-205": h1=5  h2=7  h3=14
 mảng:  0 0 1 0 0 1 0 1 0 0 0 1 0 0 1 0
            ^     ^   ^       ^     ^
 kiểm tra "p-333": h=2, 9, 14  -> bit 9 = 0  -> CHẮC CHẮN chưa có
 kiểm tra "p-777": h=5, 11, 2  -> cả ba = 1  -> "có thể có" (thực ra chưa: false positive)
```

Mảng càng đầy bit 1, tỉ lệ nhầm càng cao. Đó là lý do phải chọn m theo số phần tử dự kiến.

### 3.2 Chọn kích thước

Với n phần tử và tỉ lệ false positive mong muốn p, kích thước tối ưu là `m = −n·ln(p) / (ln 2)²` bit và số hàm băm `k = (m/n)·ln 2`. Quy ra con số dễ nhớ:

| Tỉ lệ nhầm p | Bit cho mỗi phần tử | Số hàm băm k | 10 triệu phần tử |
|---|---|---|---|
| 1% | khoảng 9,6 | 7 | khoảng 12 MB |
| 0,1% | khoảng 14,4 | 10 | khoảng 18 MB |
| 0,01% | khoảng 19,2 | 13 | khoảng 24 MB |

Hai điều rút ra: mỗi lần giảm tỉ lệ nhầm 10 lần chỉ tốn thêm khoảng 4,8 bit mỗi phần tử; và **kích thước không phụ thuộc độ dài phần tử**: URL 200 ký tự hay id 8 byte đều tốn như nhau.

Nếu thêm nhiều hơn n dự kiến, tỉ lệ nhầm tăng nhanh: filter thiết kế cho 10 triệu phần tử, 1% nhầm, khi chứa 20 triệu phần tử sẽ nhầm khoảng 15%. Cần theo dõi số phần tử đã thêm và dựng filter lớn hơn trước khi chạm ngưỡng (hoặc dùng biến thể *scalable Bloom filter* tự thêm tầng mới).

### 3.3 Không xoá được

Không thể tắt bit khi xoá một phần tử, vì bit đó có thể đang được phần tử khác dùng chung; tắt đi sẽ sinh **false negative**, phá vỡ lời hứa "không thì chắc chắn không". Các cách xử lý:

- **Dựng lại định kỳ** từ dữ liệu gốc (ví dụ mỗi đêm).
- **Xoay vòng theo thời gian**: bài 2 (sản phẩm đã xem 30 ngày) dùng một filter mỗi ngày, kiểm tra trên 30 filter gần nhất, xoá filter của ngày thứ 31.
- **Counting Bloom filter** (mỗi vị trí là bộ đếm nhỏ thay vì một bit) hoặc **Cuckoo filter**: xoá được, đổi lại tốn bộ nhớ hơn hoặc phức tạp hơn.

### 3.4 Dùng ở đâu

- **Tránh đọc đĩa vô ích**: Cassandra, HBase, RocksDB giữ một Bloom filter cho mỗi file dữ liệu (SSTable); đọc một khoá chỉ mở những file mà filter nói "có thể có".
- **Lọc trước một lời gọi đắt**: kiểm tra id sản phẩm có tồn tại trước khi hỏi cache và database, chặn truy vấn id rác (*cache penetration*, xem bài [Cache với Redis](redis-caching-patterns)).
- **Loại trùng trong luồng lớn**: crawler kiểm tra URL đã thu thập chưa; feed loại bài người dùng đã xem.

Điểm chung: một false positive chỉ gây **mất mát nhỏ chấp nhận được** (bỏ qua một URL chưa crawl, không gợi ý một sản phẩm chưa xem), còn false negative thì không được phép.

## 4. HyperLogLog: đếm phần tử khác nhau với 12 KB

Phần này giải thích vì sao có thể đếm hàng tỉ phần tử khác nhau bằng vài KB, và những phép toán HLL làm được hay không làm được.

### 4.1 Trực giác

Tung một đồng xu cho tới khi ra mặt ngửa. Nếu có người kể "lần dài nhất tôi tung được 10 lần sấp liên tiếp", bạn đoán họ đã thử khoảng 2^10 ≈ 1.000 lượt, vì chuỗi 10 lần sấp có xác suất 1/1.024. HyperLogLog áp dụng đúng ý đó lên giá trị băm: băm từng phần tử thành chuỗi bit "như ngẫu nhiên", đếm số bit 0 ở đầu; thấy chuỗi 0 càng dài thì càng nhiều phần tử khác nhau đã đi qua. Phần tử **trùng** cho cùng giá trị băm nên không làm thay đổi gì: HLL tự nhiên chỉ đếm phần tử khác nhau.

Một quan sát đơn lẻ dao động rất mạnh, nên HLL chia luồng thành m nhóm (*register*) theo vài bit đầu của giá trị băm, mỗi nhóm nhớ chuỗi 0 dài nhất của riêng nó, rồi lấy trung bình điều hoà của các nhóm.

### 4.2 Sai số và bộ nhớ

Sai số chuẩn của HLL xấp xỉ `1,04 / √m`. Redis dùng m = 16.384 register, mỗi register 6 bit, tức khoảng **12 KB** cho một HLL đầy đủ, sai số chuẩn **0,81%**, đếm được tới hàng tỉ phần tử. HLL có ít phần tử được Redis lưu ở dạng thưa (*sparse*), nhỏ hơn nhiều.

Với bài 1: 2 triệu sản phẩm × tối đa 12 KB ≈ 24 GB nếu mọi HLL đều đầy, thực tế ít hơn nhiều vì phần lớn sản phẩm có ít người xem và nằm ở dạng thưa. So với khoảng 500 GB của cách chính xác, và quan trọng hơn: bộ nhớ không tăng theo lượng truy cập.

### 4.3 Gộp được, nhưng giao thì không

HLL **gộp được**: lấy max từng register của hai HLL cho ra HLL của **hợp** hai tập. Hệ quả rất có giá trị:

- Khách khác nhau của **cả tuần** = gộp 7 HLL theo ngày, không cần dữ liệu gốc.
- 20 instance mỗi cái giữ HLL riêng, gửi về để gộp, thay vì gửi từng sự kiện.

Ngược lại, HLL **không tính tốt phép giao** ("bao nhiêu khách xem cả sản phẩm A lẫn B"). Có thể tính |A ∩ B| = |A| + |B| − |A ∪ B|, nhưng sai số tuyệt đối của ba số hạng cộng dồn; khi phần giao nhỏ so với từng tập, sai số có thể lớn hơn chính kết quả. Bài toán giao cần cấu trúc khác (như MinHash) hoặc tính chính xác trên tập nhỏ hơn.

## 5. Count-Min Sketch và top-K

Phần này giải quyết bài 3: đếm tần suất của từng phần tử trong một luồng khổng lồ mà không giữ bộ đếm riêng cho từng phần tử.

### 5.1 Cơ chế

**Count-Min Sketch** là một bảng d hàng × w cột bộ đếm, mỗi hàng có một hàm băm riêng.

1. **Ghi** phần tử x: với mỗi hàng i, tăng ô `[i][h_i(x)]` thêm 1.
2. **Đọc** tần suất của x: lấy **giá trị nhỏ nhất** trong d ô `[i][h_i(x)]`.

```text
 d = 3 hàng, w = 8 cột. Ghi "iphone" (5 lần), "ốp lưng" (2 lần)
          c0 c1 c2 c3 c4 c5 c6 c7
 hàng 0:   0  5  0  0  2  0  0  0     iphone->c1, ốp lưng->c4
 hàng 1:   0  0  0  7  0  0  0  0     iphone->c3, ốp lưng->c3  (va chạm!)
 hàng 2:   2  0  0  0  0  5  0  0     iphone->c5, ốp lưng->c0
 đọc "ốp lưng": min(2, 7, 2) = 2  -> đúng, nhờ lấy min qua các hàng
```

Va chạm chỉ làm ô **tăng thêm**, nên ước lượng **chỉ có thể dư, không bao giờ thiếu**; lấy min qua nhiều hàng làm giảm phần dư. Với tổng số lần ghi N, chọn `w = ⌈e/ε⌉` và `d = ⌈ln(1/δ)⌉` thì sai số dư không quá ε·N với xác suất ít nhất 1 − δ. Ví dụ ε = 0,001 và δ = 0,01 cho w = 2.719, d = 5: khoảng 13.600 bộ đếm, chừng 54 KB với bộ đếm 4 byte.

Cần hiểu đúng giới hạn: sai số tính theo **tổng lượng dữ liệu** N, không theo tần suất của từng phần tử. Với N = 10 triệu lượt tìm, sai số tới 10.000 lần: chính xác cho từ khoá phổ biến (hàng trăm nghìn lượt), vô nghĩa cho từ khoá hiếm (vài lượt). Count-Min Sketch là công cụ cho **heavy hitter**, không phải cho đuôi dài.

### 5.2 Top-K

Count-Min Sketch trả lời "x xuất hiện bao nhiêu lần" nhưng không tự liệt kê được phần tử nào nhiều nhất. Cách ghép phổ biến: mỗi khi ghi x, đọc lại ước lượng của x, và duy trì một **min-heap kích thước K** chứa K phần tử có ước lượng lớn nhất. Heap chỉ chứa K phần tử nên bộ nhớ vẫn nhỏ. Redis 8 có sẵn các kiểu `CMS.*` và `TOPK.*` (trước đó qua module RedisBloom) nếu bạn không muốn tự cài đặt.

### 5.3 Cửa sổ thời gian

"Thịnh hành trong 5 phút gần nhất" cần quên dữ liệu cũ, mà Count-Min Sketch không trừ được một cách an toàn. Cách thông dụng là giữ **một sketch cho mỗi phút**: ước lượng 5 phút gần nhất bằng tổng ước lượng của 5 sketch phút gần nhất (Count-Min Sketch cùng kích thước và cùng hàm băm cộng được theo từng ô), và bỏ sketch của phút thứ 6.

## 6. Đếm trên nhiều instance

Phần này nối các cấu trúc trên vào kiến trúc nhiều node, nơi chúng thực sự toả sáng nhờ tính chất gộp được.

Với 30 instance search service, cách ngây thơ là gửi từng lượt tìm tới một bộ đếm trung tâm (Redis `INCR` cho từng từ khoá): một lượt tìm thành một lượt gọi mạng, và từ khoá hot tạo **hot key** trên Redis. Cách dùng sketch:

```text
 search-1: CMS phút 10:05 (cục bộ, trong bộ nhớ) --\
 search-2: CMS phút 10:05                         ---> mỗi 10 giây gửi sketch
 ...                                               /    (54 KB) về aggregator
 search-30: CMS phút 10:05                     --/
                                                   aggregator cộng 30 sketch,
                                                   cập nhật top-K, lưu Redis
```

Mỗi instance ghi vào sketch trong bộ nhớ (vài trăm nano giây, không gọi mạng), định kỳ gửi cả sketch về một nơi gộp. Lưu lượng mạng tỉ lệ với **số instance × kích thước sketch**, không tỉ lệ với lượng request. Điều kiện bắt buộc: mọi instance dùng **cùng kích thước và cùng hạt giống băm**, nếu không các ô không cộng được với nhau. HLL làm được đúng như vậy cho bài đếm khách khác nhau.

## 7. Code minh hoạ

Phần này cho ba đoạn code ngắn ứng với ba bài toán ở mục 1.

Đoạn đầu dùng Bloom filter của Guava để loại sản phẩm khách đã xem khi dựng danh sách gợi ý. Để ý tham số thứ hai và thứ ba của `create`: số phần tử dự kiến và tỉ lệ nhầm, từ đó Guava tự tính m và k.

```java
// Một filter cho mỗi khách mỗi ngày; filter của 30 ngày được tuần tự hoá lưu ở Redis
BloomFilter<String> seenToday = BloomFilter.create(
        Funnels.stringFunnel(StandardCharsets.UTF_8), 2_000, 0.01);   // 2.000 sản phẩm/ngày, 1% nhầm

List<String> filterUnseen(List<String> candidates, List<BloomFilter<String>> last30Days) {
    return candidates.stream()
            .filter(p -> last30Days.stream().noneMatch(f -> f.mightContain(p)))  // "không" thì chắc chắn chưa xem
            .limit(50)
            .toList();
}
```

False positive ở đây nghĩa là thỉnh thoảng một sản phẩm chưa xem bị loại khỏi gợi ý: chấp nhận được. Mỗi filter khoảng 2,4 KB, 30 filter khoảng 72 KB cho mỗi khách hoạt động.

Đoạn thứ hai đếm khách xem khác nhau bằng HyperLogLog của Redis qua Spring Data Redis, và gộp 7 ngày thành số liệu tuần:

```java
void recordView(String productId, String customerId, LocalDate day) {
    String key = "uv:" + productId + ":" + day;                 // uv:p-101:2026-11-22
    redis.opsForHyperLogLog().add(key, customerId);             // PFADD, trùng khách không làm tăng số
    redis.expire(key, Duration.ofDays(35));
}

long weeklyUniqueViewers(String productId, LocalDate end) {
    String[] keys = IntStream.range(0, 7)
            .mapToObj(i -> "uv:" + productId + ":" + end.minusDays(i))
            .toArray(String[]::new);
    return redis.opsForHyperLogLog().size(keys);                // PFCOUNT nhiều key = đếm trên hợp
}
```

`PFCOUNT` với nhiều key trả về số phần tử khác nhau của **hợp** các tập, chính là tính chất gộp ở mục 4.3: một khách xem cả bảy ngày chỉ được tính một lần.

Đoạn cuối là Count-Min Sketch tối giản, gộp được, đủ để thấy cơ chế ở mục 5. Để ý hàm `merge` chỉ cộng từng ô và kiểm tra hai sketch cùng kích thước.

```java
public final class CountMinSketch {
    private final int depth, width;
    private final long[][] table;

    public CountMinSketch(int depth, int width) {
        this.depth = depth; this.width = width; this.table = new long[depth][width];
    }

    private int bucket(String item, int row) {
        long h = Hashing.murmur3_128(row).hashString(item, StandardCharsets.UTF_8).asLong();
        return (int) Math.floorMod(h, (long) width);           // hạt giống = số hàng: mọi instance giống nhau
    }

    public void add(String item) {
        for (int r = 0; r < depth; r++) table[r][bucket(item, r)]++;
    }

    public long estimate(String item) {
        long min = Long.MAX_VALUE;
        for (int r = 0; r < depth; r++) min = Math.min(min, table[r][bucket(item, r)]);
        return min;                                             // chỉ dư, không thiếu
    }

    public void merge(CountMinSketch other) {
        if (other.depth != depth || other.width != width) throw new IllegalArgumentException("shape");
        for (int r = 0; r < depth; r++)
            for (int c = 0; c < width; c++) table[r][c] += other.table[r][c];
    }
}
```

Bản production cần thêm đồng bộ hoá khi nhiều thread cùng ghi (ví dụ `LongAdder` hoặc mỗi thread một sketch rồi gộp) và cách tuần tự hoá để gửi qua mạng.

## 8. Bẫy thường gặp

- **Dùng kết quả xác suất cho quyết định cứng.** Bloom filter nói "mã giảm giá này đã dùng" rồi từ chối khách là sai: false positive biến thành khiếu nại. Bloom filter chỉ được phép dẫn tới hành động "rẻ khi nhầm"; quyết định cứng phải kiểm tra lại ở nguồn chính xác.
- **Filter quá tải.** Tạo Bloom filter cho 1 triệu phần tử rồi để nó chứa 10 triệu: tỉ lệ nhầm vượt 50%, filter gần như luôn trả lời "có thể có" và mất tác dụng. Theo dõi số phần tử đã thêm so với n thiết kế.
- **Gộp sketch khác cấu hình.** Hai instance khác phiên bản thư viện, khác hạt giống băm, hoặc khác kích thước: phép gộp vẫn chạy nhưng cho kết quả rác, không có lỗi nào. Đóng gói cấu hình sketch như một hằng số dùng chung và kiểm tra khi gộp.
- **Đọc ước lượng cho phần tử hiếm.** Count-Min Sketch báo một từ khoá xuất hiện 9.000 lần trong khi thực tế là 3. Chỉ tin ước lượng vượt xa ngưỡng sai số ε·N.
- **Tính phép giao bằng HLL.** "Khách xem cả A và B" bằng công thức bao hàm loại trừ cho ra số âm hoặc lớn hơn cả hai tập. Không dùng HLL cho phép giao trừ khi các tập có cùng cỡ và phần giao lớn.

## 9. So sánh và khi nào chọn

| | Chính xác (set, map) | Bloom filter | HyperLogLog | Count-Min Sketch |
|---|---|---|---|---|
| Trả lời | Mọi thứ | Có trong tập? | Bao nhiêu khác nhau? | Bao nhiêu lần? |
| Bộ nhớ | Tăng theo dữ liệu | Theo n và p | Cố định 12 KB | Theo ε, δ |
| Sai số | Không | Chỉ false positive | Khoảng ±0,81% | Chỉ đếm dư |
| Xoá | Được | Không (trừ biến thể) | Không | Không an toàn |
| Gộp nhiều node | Tốn băng thông | OR bit (cùng cấu hình) | Max từng register | Cộng từng ô |
| Liệt kê phần tử | Được | Không | Không | Không (cần heap top-K) |

Quy tắc ngắn: bắt đầu bằng cách chính xác; chuyển sang sketch khi tính ra bộ nhớ hoặc lưu lượng mạng vượt ngân sách **và** câu hỏi chấp nhận được sai số. Khi dùng, ghi rõ trên giao diện hay báo cáo rằng con số là ước lượng.

## 10. Góc phỏng vấn

Ba cấu trúc này thường xuất hiện như một chi tiết "ăn điểm" trong bài lớn: crawler, đếm lượt xem, trending, chống trùng.

:::interview "Thiết kế chức năng hiển thị top 10 từ khoá tìm kiếm thịnh hành trong 5 phút gần nhất"
**Trả lời tốt:** Ước lượng tải (ví dụ 50.000 lượt tìm mỗi giây trên 30 instance) để cho thấy đếm chính xác từng từ khoá ở một nơi trung tâm tạo hot key và lưu lượng mạng lớn. Đề xuất Count-Min Sketch cục bộ ở mỗi instance theo từng phút, kèm heap top-K; định kỳ gửi sketch về aggregator để cộng, giữ 5 sketch phút gần nhất cho cửa sổ trượt. Nói rõ sai số chỉ dư và tính theo tổng lượt, nên đúng cho từ khoá phổ biến và đó chính là cái cần. Nhắc điều kiện gộp: cùng kích thước, cùng hạt giống băm. Nếu dữ liệu đủ nhỏ, có thể đếm chính xác bằng stream processing (Kafka Streams, Flink) theo cửa sổ.

**Bị trừ điểm:** `SELECT keyword, COUNT(*) ... GROUP BY` trên bảng log mỗi lần trang chủ tải; không phân biệt bài toán đếm tần suất với đếm phần tử khác nhau; dùng sketch mà không nói được sai số kiểu gì.
:::

## Key takeaways

- Sketch đổi sai số nhỏ có giới hạn lấy bộ nhớ nhỏ hơn hàng nghìn lần; không dùng cho tiền, quyền hay quyết định cứng.
- Bloom filter: "không" thì chắc chắn, "có" thì có thể nhầm; 1% nhầm tốn khoảng 9,6 bit mỗi phần tử, không xoá được.
- HyperLogLog đếm phần tử khác nhau với 12 KB, sai số khoảng 0,81%; gộp được (hợp) nhưng tính giao rất kém.
- Count-Min Sketch chỉ đếm dư, sai số theo tổng lượng dữ liệu: hợp cho heavy hitter và top-K, không cho đuôi dài.
- Tính chất gộp được cho phép đếm cục bộ ở mỗi instance rồi gửi sketch về gộp, với điều kiện cùng cấu hình và hạt giống băm.
