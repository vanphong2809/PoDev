---
id: art-system-design-consistent-hashing
slug: system-design-consistent-hashing
title: "Consistent hashing: phân phối khoá cho cụm cache và database khi thêm bớt node"
summary: "Vì sao hash mod N làm xáo trộn gần hết khoá khi thêm một node, vòng hash và consistent hashing, virtual node để phân bố đều, nhân bản trên vòng, và các lựa chọn khác như hash slot của Redis Cluster."
topic: system-design
subtopic: "Core"
level: intermediate
readTimeMin: 25
tags: [consistent-hashing, hash-ring, virtual-nodes, sharding, rendezvous-hashing, redis-cluster]
updatedAt: 2026-11-13
relatedQuestions: [q-system-design-22]
relatedArticles: [system-design-caching, system-design-scaling-basics, system-design-consistency-cap, system-design-id-generation, system-design-ride-hailing]
---

Khi dữ liệu không còn vừa một máy, câu hỏi đầu tiên là: khoá này nằm ở máy nào? Cách tự nhiên nhất, `hash(khoá) mod số_máy`, chạy rất tốt cho tới ngày bạn thêm một máy và gần như mọi khoá đổi chỗ cùng lúc. Với cụm cache, điều đó nghĩa là cache gần như trống trong một giây và database nhận toàn bộ tải. Consistent hashing giải quyết đúng vấn đề này, và các biến thể của nó có mặt trong Cassandra, DynamoDB, load balancer và nhiều thư viện cache.

## 1. Tổng quan: consistent hashing là gì và tại sao cần

Mục này trả lời: phân phối khoá giữa nhiều node gặp vấn đề gì, consistent hashing giải quyết ra sao, và khi nào không cần nó.

### 1.1 Vấn đề cần giải quyết

Cache sản phẩm của **ShopNow** chạy trên 4 node Redis độc lập (không phải Redis Cluster), mỗi node 32 GB. Ứng dụng chọn node bằng `hash(productId) % 4`. Trước đợt 11/11, đội thêm node thứ năm để có thêm bộ nhớ:

- Ngay sau khi deploy cấu hình mới, tỉ lệ trúng cache rơi từ 95% xuống khoảng 20%.
- PostgreSQL nhận gấp 15 lần truy vấn bình thường, độ trễ trang sản phẩm vọt lên vài giây trong 20 phút cho tới khi cache được nạp lại.
- Một tháng sau, node 3 hỏng phần cứng; cấu hình đổi thành `% 4` và sự cố lặp lại y hệt, lần này đúng giờ cao điểm.

Dữ liệu không mất (cache chỉ là bản sao), nhưng **vị trí** của gần như mọi khoá đã thay đổi, nên mọi lần đọc đều trượt.

### 1.2 Consistent hashing là gì

**Consistent hashing** là cách gán khoá cho node sao cho khi thêm hoặc bớt một node, chỉ một phần nhỏ khoá (khoảng `1/N` với N node) phải chuyển chỗ, thay vì gần như tất cả. Ý tưởng: đặt cả **node** lẫn **khoá** lên cùng một **vòng tròn** giá trị hash; mỗi khoá thuộc về node **đầu tiên gặp được khi đi theo chiều kim đồng hồ** từ vị trí của khoá.

Hình dung một bàn tròn có các bát món ăn đặt rải rác, và mỗi khách ngồi quanh bàn phụ trách những bát nằm giữa ghế của người bên trái và ghế của mình. Có thêm một khách mới ngồi vào giữa hai người, họ chỉ nhận lại một phần bát của người ngồi ngay bên phải; mọi khách khác vẫn giữ nguyên phần của mình. Nếu thay vào đó, bát được chia theo "số thứ tự bát chia lấy dư cho số khách", thêm một khách là gần như mọi bát đổi chủ.

```text
                    0 / 2^32
                 .-'''''''-.
          Node D            Node A          khoá k1 (hash 1.200) -> đi theo chiều kim đồng hồ -> gặp Node A
        .'                        '.        khoá k2 (hash 2.900) -> gặp Node B
       |                            |
        '.                        .'
          Node C            Node B
                 '-._____.-'
```

### 1.3 Dùng để làm gì

- **Cụm cache phân tán phía client**: chọn node Memcached hoặc Redis cho mỗi khoá.
- **Database phân tán**: Cassandra, DynamoDB, Riak phân chia dữ liệu theo vòng hash.
- **Load balancer giữ "độ dính" theo khoá**: cùng một URL luôn tới cùng một instance để cache cục bộ của instance đó hiệu quả (Nginx `hash ... consistent`, Envoy ring hash).
- **Phân việc giữa các worker**: mỗi worker phụ trách một phần khách hàng, thêm worker không xáo trộn toàn bộ.

### 1.4 Vì sao dùng (và khi nào không cần)

| Cách phân phối | Thêm/bớt 1 node trong N | Phân bố | Độ phức tạp |
|---|---|---|---|
| `hash mod N` | Khoảng `N/(N+1)` khoá đổi chỗ (4 lên 5 node: khoảng 80%) | Đều | Rất thấp |
| Consistent hashing không virtual node | Khoảng `1/N` khoá đổi chỗ | Có thể rất lệch | Thấp |
| Consistent hashing có virtual node | Khoảng `1/N`, rải đều cho nhiều node | Gần đều | Trung bình |
| Bảng ánh xạ cố định (hash slot) | Chỉ các slot được chỉ định dời đi | Đều, điều khiển được | Cần nơi lưu bảng ánh xạ |

**Khi nào không cần:** số node gần như không đổi và việc đổi chỗ toàn bộ là chấp nhận được (dời dữ liệu có kế hoạch trong cửa sổ bảo trì); hoặc hệ thống đã lo việc này cho bạn (Redis Cluster, Kafka, Cassandra): bạn chỉ cần hiểu cơ chế để chọn khoá đúng, không cần tự cài.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Caching](system-design-caching) (cache-aside, vì sao cache trống làm dội database); biết khái niệm hàm băm.

- **Mục 2**: thuật ngữ.
- **Mục 3**: vì sao `mod N` xáo trộn; vòng hash; virtual node; nhân bản trên vòng; các lựa chọn thay thế.
- **Mục 4**: cài vòng hash bằng Java, đo lượng khoá đổi chỗ và độ đều, dùng consistent hashing trong Nginx, làm việc với hash slot của Redis Cluster.
- **Mục 5–6**: các bẫy; so sánh các cách.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được vì sao consistent hashing chỉ dời khoảng `1/N` khoá, vì sao cần virtual node, và chọn được cách phân phối khoá phù hợp cho một cụm.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Hàm băm** | Hàm biến khoá thành số nguyên phân bố đều | MurmurHash3, xxHash |
| **Không gian hash** | Tập giá trị hàm băm có thể trả về | 0 tới 2^32 − 1 |
| **Vòng hash** (hash ring) | Không gian hash uốn thành vòng: giá trị lớn nhất nối lại về 0 | |
| **Token** | Vị trí của một node (hoặc virtual node) trên vòng | `hash("redis-2#17")` |
| **Virtual node** (vnode) | Một node vật lý có nhiều token trên vòng | 150 vnode mỗi node |
| **Successor** | Node đầu tiên theo chiều kim đồng hồ từ một vị trí | Chủ sở hữu của khoá |
| **Preference list** | Danh sách N node kế tiếp giữ các bản sao của khoá | 3 node cho hệ số nhân bản 3 |
| **Hash slot** | Số ngăn cố định; khoá vào ngăn, ngăn được gán cho node | Redis Cluster: 16.384 slot |
| **Rendezvous hashing** | Mỗi khoá tính điểm với từng node, chọn node điểm cao nhất | Còn gọi HRW hashing |

**Mô hình tư duy:** `mod N` gắn vị trí của khoá vào **số lượng** node, nên số lượng đổi là mọi thứ đổi. Consistent hashing gắn vị trí của khoá vào **vị trí tương đối** giữa khoá và các node trên vòng, nên thêm một node chỉ ảnh hưởng tới **hàng xóm** của nó.

## 3. Cơ chế hoạt động

Mục này giải thích vì sao `mod N` thất bại, cách vòng hash và virtual node hoạt động, cách nhân bản trên vòng, và các cách khác đạt cùng mục tiêu.

### 3.1 Vì sao `hash mod N` xáo trộn gần hết khoá

Khoá thuộc node `hash(khoá) mod N`. Khi N đổi thành N + 1, khoá **giữ nguyên** node chỉ khi `hash mod N` và `hash mod (N+1)` cho cùng kết quả, điều xảy ra với khoảng `1/(N+1)` số khoá. Ví dụ với 4 lên 5 node:

```text
hash   mod 4   mod 5   đổi node?
  12     0       2       có
  13     1       3       có
  14     2       4       có
  15     3       0       có
  16     0       1       có
  20     0       0       không
  21     1       1       không
```

Trên một lượng lớn khoá, khoảng **80%** đổi node khi đi từ 4 lên 5, và khoảng 75% khi đi từ 4 xuống 3. Với cụm cache, mỗi khoá đổi node là một lần trượt cache: đúng con số "tỉ lệ trúng rơi từ 95% xuống 20%" ở mục 1.1.

Hệ quả thực tế: `mod N` chỉ chấp nhận được khi N gần như không bao giờ đổi, hoặc khi mỗi lần đổi đi kèm một quá trình dời dữ liệu có kiểm soát.

### 3.2 Vòng hash: thêm một node chỉ ảnh hưởng hàng xóm

Các bước của consistent hashing:

1. **Đặt node lên vòng**: mỗi node có một token = `hash(tên node)`, là một điểm trên vòng 0 tới 2^32 − 1.
2. **Đặt khoá lên vòng**: vị trí khoá = `hash(khoá)`, dùng **cùng** hàm băm.
3. **Tìm chủ**: đi theo chiều kim đồng hồ từ vị trí khoá, node đầu tiên gặp là chủ; đi quá điểm lớn nhất thì vòng lại từ 0.
4. **Thêm node X**: X đặt tại token của nó, nằm giữa hai node P (phía trước) và S (phía sau, theo chiều kim đồng hồ). Chỉ những khoá nằm trên cung từ P tới X, trước đây thuộc S, giờ thuộc X. Mọi khoá khác giữ nguyên chủ.
5. **Bớt node X**: các khoá của X chuyển sang node kế tiếp S; không khoá nào khác bị ảnh hưởng.

```flow
title: Thêm node E vào vòng: chỉ các khoá trên một cung đổi chủ
actors: Ứng dụng, Vòng hash, Redis C, Redis E (mới)
Ứng dụng -> Vòng hash: thêm Redis E tại token 7.400 | E nằm giữa B (token 5.100) và C (token 9.800).
Vòng hash -> Vòng hash: chỉ cung (5.100, 7.400] đổi chủ từ C sang E | Khoảng 1/5 khoá nếu các cung xấp xỉ đều nhau.
Ứng dụng -> Vòng hash: chủ của product:101 (hash 6.200)?
Vòng hash --> Ứng dụng: Redis E | Khoá này trước đây thuộc C.
Ứng dụng -> Redis E (mới): GET product:101
Redis E (mới) --> Ứng dụng: trượt cache, đọc database rồi ghi vào E | Chỉ các khoá trên cung đó trượt.
Ứng dụng -> Vòng hash: chủ của product:202 (hash 8.900)?
Vòng hash --> Ứng dụng: vẫn là Redis C | Khoá ngoài cung không bị ảnh hưởng, vẫn trúng cache.
```

Tra cứu "node đầu tiên theo chiều kim đồng hồ" là tìm phần tử nhỏ nhất **lớn hơn hoặc bằng** vị trí khoá trong một tập token đã sắp xếp: một cây tìm kiếm (`TreeMap.ceilingEntry` trong Java) cho O(log số_token), hoặc tìm nhị phân trên mảng đã sắp.

Hệ quả thực tế: thêm node thứ năm vào cụm 4 node chỉ làm khoảng 20% khoá trượt cache, và chúng trượt trên **một** node, không phải trên toàn cụm. Kết hợp với việc thêm node từ từ (mục 4.2), database chỉ nhận thêm một phần nhỏ tải.

### 3.3 Virtual node: phân bố đều và chia đều tải khi node hỏng

Với một token mỗi node, vị trí các token là ngẫu nhiên, nên độ dài các cung chênh lệch rất nhiều: với 4 node, một node có thể giữ 40% vòng trong khi node khác giữ 10%. Hai hệ quả xấu:

1. **Lệch tải và lệch bộ nhớ**: node giữ cung dài đầy trước.
2. **Node hỏng đổ hết sang một hàng xóm**: toàn bộ khoá của node hỏng chuyển sang **một** node kế tiếp, node đó nhận gấp đôi tải đúng lúc cụm đang yếu.

**Virtual node** giải quyết cả hai: mỗi node vật lý có nhiều token (ví dụ 150), tính bằng `hash("redis-2#0")`, `hash("redis-2#1")`, … Vòng có 4 × 150 = 600 điểm rải đều.

```flow
title: Tra khoá trên vòng có virtual node, và khi một node vật lý bị gỡ
actors: Ứng dụng, Vòng 600 token, Redis A, Redis C
Ứng dụng -> Vòng 600 token: ceiling(hash(product:101) = 6.200)
Vòng 600 token --> Ứng dụng: token 6.231 = "redis-A#87" | Token thuộc vnode số 87 của Redis A.
Ứng dụng -> Redis A: GET product:101
note: Redis A hỏng, 150 token của A bị gỡ khỏi vòng
Ứng dụng -> Vòng 600 token: ceiling(6.200) trên 450 token còn lại
Vòng 600 token --> Ứng dụng: token 6.540 = "redis-C#12" | Khoá này của A đi sang C.
note Redis C: các khoá khác của A rơi vào B, C, D gần như đều nhau | 150 cung của A có 150 hàng xóm khác nhau, thuộc cả ba node còn lại.
```

Các tính chất của virtual node:

- **Độ lệch giảm theo số vnode**: với vài trăm vnode mỗi node, phần vòng của mỗi node thường chỉ lệch vài phần trăm so với mức trung bình; độ lệch giảm theo căn bậc hai của số vnode (mục 4.2 đo cụ thể).
- **Trọng số**: node có gấp đôi bộ nhớ nhận gấp đôi số vnode và gấp đôi phần vòng.
- **Chi phí**: vòng lớn hơn (600 điểm thay vì 4), tra cứu thêm vài bước so sánh; không đáng kể.
- **Node hỏng chia đều**: như sơ đồ trên, tải của node hỏng rải ra mọi node còn lại.

### 3.4 Nhân bản trên vòng

Database phân tán theo kiểu Dynamo (Cassandra, Riak, DynamoDB) dùng vòng hash cho cả nhân bản: mỗi khoá được lưu trên **R node vật lý khác nhau** kế tiếp nhau theo chiều kim đồng hồ (*preference list*). Các bước:

1. Tìm token đầu tiên sau vị trí khoá, đó là bản sao thứ nhất.
2. Đi tiếp theo chiều kim đồng hồ, **bỏ qua** các token thuộc node vật lý đã chọn (vì có virtual node, token kế tiếp có thể cùng node), cho tới khi đủ R node khác nhau.
3. Cassandra còn có chiến lược chọn bản sao **khác rack, khác datacenter** để một rack mất điện không mất mọi bản sao.

Đọc và ghi trên các bản sao theo quorum (`R + W > N`) được giải thích ở bài [CAP và các mô hình nhất quán](system-design-consistency-cap). Khi thêm node, các bản sao trên cung bị ảnh hưởng phải được **dời** (stream dữ liệu từ node cũ sang node mới) trước khi node mới bắt đầu phục vụ đọc, khác với cache nơi trượt chỉ cần nạp lại.

### 3.5 Những cách khác để đạt cùng mục tiêu

Vòng hash không phải cách duy nhất để thêm bớt node mà ít khoá đổi chỗ:

| Cách | Ý tưởng | Ưu | Nhược |
|---|---|---|---|
| **Vòng hash + vnode** | Đi theo chiều kim đồng hồ tới token gần nhất | Thêm bớt node bất kỳ, phổ biến | Cần vnode để đều, tra cứu O(log n) |
| **Rendezvous (HRW)** | Với mỗi khoá, tính `hash(khoá, node)` cho mọi node, chọn điểm cao nhất | Đều mà không cần vnode, cài đặt rất ngắn | Tra cứu O(số node); chậm khi có hàng nghìn node |
| **Jump consistent hash** | Thuật toán của Google ánh xạ khoá vào số thứ tự 0…N−1, chỉ khoảng `1/(N+1)` khoá đổi khi tăng N | Rất nhanh, không cần bộ nhớ | Chỉ thêm hoặc bớt node **ở cuối** danh sách, không bỏ được node giữa |
| **Hash slot cố định** | Khoá vào một trong K slot cố định (`hash mod K`, K không đổi); bảng ánh xạ slot sang node | Dời từng slot có kiểm soát, đều tuyệt đối | Cần lưu và đồng bộ bảng ánh xạ |

Redis Cluster dùng cách cuối: 16.384 slot, slot của khoá là `CRC16(khoá) mod 16384`; mỗi node giữ một tập slot; thêm node là **dời** một số slot sang nó (bài [Redis Cluster hash slot](redis-cluster-hash-slots)). Kafka cũng tương tự với partition (số partition cố định, partition được gán cho broker). Ý tưởng "số ngăn cố định, nhiều hơn số node, gán ngăn cho node" chính là "shard logic" trong bài [Partitioning và sharding](database-partitioning-sharding).

Hệ quả thực tế: tự cài consistent hashing hợp với cụm cache phía client và với load balancer giữ độ dính theo khoá; với hệ thống lưu trữ, dùng cơ chế của chính hệ thống đó (slot, partition, vnode của Cassandra) và chỉ cần chọn khoá phân phối đúng.

## 4. Sử dụng trong thực tế

Phần này cài vòng hash cho cụm cache của ShopNow, đo hiệu quả bằng mô phỏng, dùng tính năng có sẵn của Nginx, và làm việc với hash slot của Redis Cluster.

### 4.1 Vòng hash bằng Java

Vòng là bất biến: thêm bớt node tạo vòng mới và thay tham chiếu, nên tra cứu không cần khoá (bài [Java Memory Model](java-memory-model), mục công bố object bất biến).

```java
public final class HashRing<N> {
    private final NavigableMap<Long, N> ring;                       // token -> node vật lý
    private final int vnodesPerNode;

    private HashRing(NavigableMap<Long, N> ring, int vnodesPerNode) {
        this.ring = ring;
        this.vnodesPerNode = vnodesPerNode;
    }

    public static <N> HashRing<N> of(Collection<N> nodes, int vnodesPerNode, Function<N, String> nameOf) {
        TreeMap<Long, N> ring = new TreeMap<>();
        for (N node : nodes) {
            for (int i = 0; i < vnodesPerNode; i++) {
                ring.put(hash(nameOf.apply(node) + "#" + i), node);   // token của virtual node thứ i
            }
        }
        return new HashRing<>(Collections.unmodifiableNavigableMap(ring), vnodesPerNode);
    }

    public N nodeFor(String key) {
        if (ring.isEmpty()) throw new IllegalStateException("Vòng không có node nào");
        Map.Entry<Long, N> e = ring.ceilingEntry(hash(key));        // token đầu tiên >= vị trí khoá
        return (e != null ? e : ring.firstEntry()).getValue();      // quá cuối vòng: quay về đầu
    }

    static long hash(String s) {
        return Hashing.murmur3_32_fixed().hashString(s, StandardCharsets.UTF_8).asInt() & 0xFFFFFFFFL;
    }
}
```

```java
@Component
class ShardedProductCache {
    private volatile HashRing<RedisNode> ring;

    ShardedProductCache(List<RedisNode> nodes) {
        this.ring = HashRing.of(nodes, 160, RedisNode::name);
    }

    Optional<ProductView> get(long productId) {
        String key = "product:" + productId;
        return ring.nodeFor(key).get(key, ProductView.class);
    }

    void reconfigure(List<RedisNode> nodes) {                       // khi thêm bớt node
        this.ring = HashRing.of(nodes, 160, RedisNode::name);       // thay nguyên vòng
    }
}
```

Các điểm quyết định:

1. **Hàm băm phân bố đều và ổn định giữa các phiên bản và các máy**: MurmurHash3 (thư viện Guava). **Không** dùng `String.hashCode()`: phân bố kém với chuỗi gần giống nhau, và dùng nó cho thứ cần ổn định lâu dài là gắn với chi tiết cài đặt.
2. **Tên node ổn định** (`redis-2`, không phải địa chỉ IP): thay máy giữ nguyên tên thì token không đổi, khoá không đổi chỗ.
3. **160 vnode mỗi node**: đủ đều cho cụm vài chục node (mục 4.2), vòng chỉ vài nghìn điểm.
4. **Mọi instance ứng dụng phải có cùng danh sách node** cùng lúc; hai instance có vòng khác nhau sẽ ghi và đọc cùng khoá ở hai node khác nhau. Danh sách node nên đến từ một nguồn cấu hình chung, cập nhật đồng loạt.

### 4.2 Đo lượng khoá đổi chỗ và độ đều

Trước khi tin vào lý thuyết, mô phỏng với 1 triệu khoá:

```java
@Test
void addingFifthNodeMovesAboutOneFifthOfKeys() {
    List<String> four = List.of("redis-1", "redis-2", "redis-3", "redis-4");
    List<String> five = List.of("redis-1", "redis-2", "redis-3", "redis-4", "redis-5");
    HashRing<String> before = HashRing.of(four, 160, n -> n);
    HashRing<String> after  = HashRing.of(five, 160, n -> n);

    int moved = 0;
    Map<String, Integer> load = new HashMap<>();
    for (int i = 0; i < 1_000_000; i++) {
        String key = "product:" + i;
        String a = before.nodeFor(key), b = after.nodeFor(key);
        if (!a.equals(b)) {
            moved++;
            assertThat(b).isEqualTo("redis-5");                 // khoá chỉ dời SANG node mới, không dời giữa node cũ
        }
        load.merge(b, 1, Integer::sum);
    }
    assertThat(moved / 1_000_000.0).isBetween(0.15, 0.25);     // lý thuyết: khoảng 1/5
    load.values().forEach(n -> assertThat(n).isBetween(170_000, 230_000));   // mỗi node khoảng 200.000 ± 15%
}
```

Kết quả minh hoạ khi đổi số vnode (cùng 1 triệu khoá, 5 node, phần khoá của node nhiều nhất và ít nhất):

```text
vnode/node   node nhiều nhất   node ít nhất   khoá dời khi thêm node 5
1            41%               6%             23%
20           25%               16%            21%
160          21,5%             18,7%          20,1%
```

Cách đọc: với 1 vnode, một node gánh gấp gần 7 lần node khác dù tổng số khoá dời vẫn khoảng 1/5; với 160 vnode, các node chênh nhau vài phần trăm. Assertion thứ hai trong test (khoá chỉ dời sang node mới) là tính chất quan trọng nhất: nó đảm bảo các node cũ không phải trao đổi khoá với nhau.

Để giảm thêm tác động khi thêm node vào cụm cache đang chạy, thêm node với **trọng số tăng dần** (ví dụ 20 vnode, rồi 80, rồi 160 qua vài phút), để khoá dời sang từ từ thay vì 20% cùng lúc.

### 4.3 Load balancer giữ độ dính theo khoá với Nginx

ShopNow có tầng cache trang HTML trong bộ nhớ của từng instance render. Gửi cùng một URL sản phẩm tới cùng một instance làm cache đó trúng nhiều hơn; round robin rải mỗi URL ra mọi instance, mỗi instance phải tự nạp. Nginx có sẵn consistent hashing (thuật toán ketama):

```text
upstream product_render {
    hash $request_uri consistent;          # consistent hashing theo URL
    server 10.0.2.11:8080;
    server 10.0.2.12:8080;
    server 10.0.2.13:8080 weight=2;        # máy mạnh hơn: nhiều điểm trên vòng hơn
}
```

Bỏ chữ `consistent`, Nginx dùng `hash mod N`, và thêm một instance làm gần như mọi URL đổi instance. Cái giá của độ dính theo khoá: một URL quá nóng (trang flash sale) dồn hết vào **một** instance; kết hợp với giới hạn kết nối mỗi upstream, hoặc tách trang nóng ra phục vụ qua CDN (bài [Caching](system-design-caching)).

### 4.4 Làm việc với hash slot của Redis Cluster

Nếu ShopNow dùng Redis Cluster thay vì tự phân phối, việc của ứng dụng là **chọn khoá** đúng. Một vài lệnh để thấy cơ chế:

```bash
redis-cli -c -h redis-1 CLUSTER KEYSLOT product:101
# (integer) 7586                         -> CRC16("product:101") mod 16384

redis-cli -c -h redis-1 CLUSTER KEYSLOT "{cart:42}:items"
redis-cli -c -h redis-1 CLUSTER KEYSLOT "{cart:42}:coupon"
# hai khoá cùng slot: chỉ phần trong {} được băm (hash tag)
```

Hai quy tắc cho ứng dụng:

1. **Thao tác nhiều khoá** (`MGET`, transaction `MULTI`, script Lua) chỉ chạy được khi mọi khoá nằm cùng slot. Dùng **hash tag** `{cart:42}` để nhóm các khoá của cùng một giỏ hàng.
2. **Không lạm dụng hash tag**: đặt mọi khoá dưới cùng một tag (ví dụ `{shopnow}`) dồn toàn bộ dữ liệu vào một slot, một node, và mất hẳn lợi ích phân tán.

Thêm node vào Redis Cluster là **dời slot**: `redis-cli --cluster reshard` chuyển từng slot cùng dữ liệu của nó sang node mới; trong lúc dời, client nhận phản hồi `ASK`/`MOVED` và tự gửi lại tới đúng node. Không có khoảng thời gian cache trống như ở mục 1.1, vì dữ liệu được **chuyển** chứ không phải nạp lại.

### 4.5 Rendezvous hashing cho cụm nhỏ

Worker xử lý đối soát của ShopNow chỉ có 3 tới 8 instance, mỗi instance phụ trách một phần người bán. Với số node nhỏ như vậy, rendezvous hashing (mục 3.5) đơn giản hơn vòng hash và không cần virtual node:

```java
public final class Rendezvous {
    private Rendezvous() {}

    public static String ownerOf(String key, Collection<String> nodes) {
        String best = null;
        long bestScore = Long.MIN_VALUE;
        for (String node : nodes) {
            long score = Hashing.murmur3_128().hashString(node + "|" + key, StandardCharsets.UTF_8).asLong();
            if (score > bestScore) {                    // node có điểm cao nhất cho khoá này thắng
                bestScore = score;
                best = node;
            }
        }
        return best;
    }
}

// Worker chỉ xử lý những người bán mà nó là chủ
boolean mine = Rendezvous.ownerOf("seller:" + sellerId, liveWorkers).equals(myWorkerId);
```

Vì sao nó cũng chỉ dời khoảng `1/N` khoá: mỗi khoá có một bảng điểm với mọi node; thêm node mới, khoá chỉ đổi chủ nếu node mới có điểm **cao hơn** chủ cũ, xảy ra với khoảng `1/(N+1)` khoá; bớt một node, chỉ các khoá mà node đó đang thắng mới chuyển sang node có điểm cao thứ hai. Không có vòng, không có token, phân bố đều nhờ chính hàm băm.

Các điểm quyết định:

1. **Chi phí tra cứu O(số node)**: 8 node là 8 lần băm, không đáng kể; với hàng nghìn node, vòng hash với tra cứu O(log) hợp hơn.
2. **Danh sách `liveWorkers` phải giống nhau ở mọi worker**: lấy từ một nguồn chung (ví dụ danh sách instance đang có heartbeat trong Redis hoặc database). Hai worker có danh sách khác nhau trong vài giây có thể cùng xử lý một người bán; vì vậy việc xử lý vẫn phải idempotent (bài [Idempotency](system-design-idempotency)).
3. **Muốn có bản sao thứ hai**: lấy hai node có điểm cao nhất, cùng ý tưởng với preference list ở mục 3.4.

Kiểm chứng bằng mô phỏng như mục 4.2: với 100.000 người bán và 5 worker, mỗi worker nhận khoảng 20%; thêm worker thứ sáu, khoảng 1/6 người bán đổi chủ và tất cả đều chuyển **sang** worker mới.

## 5. Bẫy thường gặp và sự cố

### 5.1 Dùng `mod N` cho cụm thay đổi kích thước

- **Triệu chứng:** thêm hoặc bớt một node cache làm tỉ lệ trúng rơi mạnh và database bị dội.
- **Nguyên nhân:** khoảng `N/(N+1)` khoá đổi node (mục 3.1).
- **Cách sửa:** consistent hashing có vnode, hoặc cơ chế slot của chính hệ thống.

### 5.2 Không có virtual node

- **Triệu chứng:** một node đầy bộ nhớ và nóng CPU trong khi node khác gần rảnh; node hỏng làm hàng xóm của nó sập theo.
- **Nguyên nhân:** một token mỗi node cho các cung rất lệch (mục 3.3).
- **Cách sửa:** vài trăm vnode mỗi node; đo phân bố bằng mô phỏng như mục 4.2.

### 5.3 Các client có vòng khác nhau

- **Triệu chứng:** dữ liệu ghi xong đọc không thấy; cùng khoá tồn tại ở hai node với hai giá trị.
- **Nguyên nhân:** một số instance chưa cập nhật danh sách node, hoặc dùng hàm băm, tên node khác nhau.
- **Cách sửa:** một nguồn cấu hình chung cho danh sách node; cùng thư viện và phiên bản hàm băm ở mọi client; với dữ liệu quan trọng, dùng hệ thống tự quản lý phân phối.

### 5.4 Khoá nóng vẫn nóng

- **Triệu chứng:** đã có consistent hashing nhưng một node vẫn quá tải vì một sản phẩm flash sale.
- **Nguyên nhân:** consistent hashing chia đều **khoá**, không chia đều **lượt truy cập**; một khoá luôn ở một node.
- **Cách sửa:** cache cục bộ cho khoá nóng hoặc nhân bản khoá (bài [Caching](system-design-caching), mục khoá nóng).

:::pitfall Hàm băm thay đổi giữa hai phiên bản
Đổi thư viện hay hàm băm (từ `String.hashCode()` sang MurmurHash) trong một lần deploy làm mọi khoá đổi chỗ, giống hệt sự cố `mod N`. Coi hàm băm và tên node là một phần của định dạng dữ liệu; đổi chúng cần kế hoạch dời dữ liệu như đổi schema.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Nhu cầu | Lựa chọn |
|---|---|
| Cụm cache phía client, thêm bớt node thường xuyên | Vòng hash + vnode (tự cài hoặc thư viện client) |
| Load balancer giữ độ dính theo URL hoặc người dùng | `hash ... consistent` của Nginx, ring hash của Envoy |
| Ít node, cần đơn giản, đều tuyệt đối | Rendezvous hashing |
| Số shard đánh số, chỉ thêm ở cuối | Jump consistent hash |
| Hệ thống lưu trữ, cần dời dữ liệu có kiểm soát | Hash slot hoặc shard logic với bảng ánh xạ (Redis Cluster, Kafka, Citus) |
| Số node cố định, không đổi | `mod N` là đủ |

Consistent hashing giải quyết **vị trí** của khoá; nó không giải quyết việc **dời dữ liệu** (với hệ thống lưu trữ), không giải quyết **khoá nóng**, và không giải quyết **nhất quán** giữa các bản sao. Đó là những vấn đề riêng, cần cơ chế riêng.

## 7. Góc phỏng vấn

:::interview "Consistent hashing giải quyết vấn đề gì của `hash mod N`? Virtual node để làm gì?"
`mod N` gắn vị trí khoá với số node, thêm một node làm khoảng `N/(N+1)` khoá đổi chỗ (4 lên 5 node: 80%), với cache là trượt hàng loạt và dội database. Consistent hashing đặt node và khoá lên vòng hash, khoá thuộc node đầu tiên theo chiều kim đồng hồ; thêm node chỉ lấy khoá của một cung, khoảng `1/N`. Virtual node cho mỗi node nhiều token: phân bố đều, hỗ trợ trọng số, và khi node hỏng thì tải chia đều cho các node còn lại. Điểm cộng: tra cứu bằng cây có thứ tự (ceiling), nhân bản trên N node kế tiếp, và so sánh với hash slot của Redis Cluster.
:::

## Key takeaways

- `hash mod N` làm khoảng `N/(N+1)` khoá đổi chỗ khi thêm một node; với cụm cache là trượt hàng loạt và dội database.
- Consistent hashing đặt node và khoá lên vòng hash; khoá thuộc node đầu tiên theo chiều kim đồng hồ, thêm bớt node chỉ dời khoảng `1/N` khoá.
- Virtual node (vài trăm token mỗi node) cho phân bố đều, hỗ trợ trọng số và chia đều tải của node hỏng.
- Mọi client phải dùng cùng hàm băm, cùng tên node, cùng danh sách node; đổi chúng là dời dữ liệu.
- Hash slot cố định (Redis Cluster, partition của Kafka) là cách khác đạt cùng mục tiêu với khả năng dời dữ liệu có kiểm soát.
