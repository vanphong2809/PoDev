---
id: art-redis-caching-patterns
slug: redis-caching-patterns
title: "Cache với Redis: nhất quán với database, stampede, penetration, avalanche"
summary: "Cache-aside trên Redis đi sâu: xoá hay cập nhật cache, xoá sau commit, race condition ghi giá cũ, chống stampede bằng mutex và làm mới sớm, cache rỗng và Bloom filter, TTL ngẫu nhiên, cache hai tầng và các sự cố thật."
topic: redis
subtopic: "Caching"
level: intermediate
readTimeMin: 26
tags: [redis, cache-aside, consistency, cache-stampede, cache-penetration, cache-avalanche, bloom-filter]
updatedAt: 2026-11-13
relatedQuestions: [q-redis-02, q-redis-16]
relatedArticles: [system-design-caching, spring-data-redis-basics, redis-atomicity-lua, redis-production-incidents, redis-real-world-problems, redis-hot-key-big-key, system-design-probabilistic-structures]
---

Thêm cache thì dễ, giữ cache đúng thì khó. Hai lỗi kinh điển của cache trên production là dữ liệu cũ nằm trong cache hàng giờ sau khi database đã đổi, và database sập ngay khoảnh khắc một key nóng hết hạn. Bài này đi sâu vào cách hai lỗi đó xảy ra với Redis và Spring Boot, cùng các kỹ thuật phòng chống đã được kiểm chứng; khái niệm cache tổng quát nằm ở bài System Design `system-design-caching`.

## 1. Tổng quan: caching pattern là gì và tại sao cần

Mục này nêu các vấn đề cache gặp ở ShopNow và vị trí của bài này so với bài caching ở System Design.

### 1.1 Vấn đề cần giải quyết

ShopNow cache trang sản phẩm 30 phút. Ba sự cố trong một quý:

- Đội giá đổi giá một sản phẩm từ 199.000 xuống 149.000 lúc 9 giờ; tới 9 giờ 40 trang vẫn hiện giá cũ, nhiều khách khiếu nại vì giỏ hàng tính giá mới. Cache đã bị xoá sau khi đổi giá, nhưng một request đọc chen vào đã ghi lại giá cũ.
- Đúng 20 giờ, sản phẩm flash sale được 30.000 người mở cùng lúc; key cache của nó hết hạn đúng lúc đó, 30.000 request cùng truy vấn database, PostgreSQL lên 100% CPU trong 40 giây.
- Một bot quét `GET /products/{id}` với id ngẫu nhiên không tồn tại; cache không bao giờ trúng, mọi request đi thẳng vào database.

Cả ba đều là hành vi bình thường của cache-aside nếu không có thêm biện pháp.

### 1.2 Caching pattern là gì

**Caching pattern** là quy tắc quyết định **ai** đọc ghi cache, **khi nào**, và **theo thứ tự nào** so với database. Mẫu phổ biến nhất với Redis là **cache-aside**: ứng dụng đọc cache trước, miss thì đọc database rồi ghi vào cache; khi ghi, ứng dụng cập nhật database rồi **xoá** key cache.

Hình dung cache như **bảng giá dán ở cửa hàng**, database là **sổ giá gốc ở văn phòng**. Đổi giá trong sổ rồi gỡ bảng cũ xuống là cách làm đúng; nhưng nếu một nhân viên vừa chép giá từ sổ (trước khi sổ được sửa) và dán lên đúng lúc bảng cũ vừa được gỡ, bảng giá sai lại xuất hiện. Phần lớn bài này nói về những khe hở như vậy.

### 1.3 Dùng để làm gì

- Giữ dữ liệu cache khớp database trong giới hạn thời gian chấp nhận được.
- Ngăn một key nóng hết hạn kéo sập database (stampede).
- Chặn truy vấn dữ liệu không tồn tại xuyên qua cache (penetration).
- Tránh cả loạt key hết hạn cùng lúc hoặc Redis mất dữ liệu kéo theo database (avalanche).

### 1.4 Vì sao chọn cache-aside (và khi nào không)

| Mẫu | Cách làm | Ưu điểm | Nhược điểm |
|---|---|---|---|
| Cache-aside | Ứng dụng tự đọc/ghi cache, xoá khi dữ liệu đổi | Đơn giản, chỉ cache thứ được đọc, Redis lỗi vẫn đọc được database | Có khe hở ghi giá cũ, miss đầu tiên chậm |
| Read/write-through | Một lớp cache đứng trước database, ứng dụng chỉ nói chuyện với lớp đó | Logic tập trung | Redis không tự làm; cần thư viện hoặc tự viết lớp |
| Write-behind | Ghi vào cache, đẩy xuống database sau | Ghi rất nhanh, gộp ghi | Có thể mất dữ liệu nếu cache mất trước khi đẩy |

Khi nào không nên cache: dữ liệu phải đúng tuyệt đối tại thời điểm đọc (số dư, tồn kho khi đặt hàng); dữ liệu đổi nhanh hơn được đọc lại; tỉ lệ hit dự kiến thấp.

### 1.5 Bài viết này đi qua những gì

- Vì sao xoá thay vì cập nhật cache, và vì sao xoá sau commit.
- Race condition ghi giá cũ và các cách thu hẹp nó.
- Stampede, penetration, avalanche: cơ chế và cách chống.
- Code Spring Boot: cache-aside tường minh, xoá sau commit, mutex, làm mới sớm, cache rỗng, Bloom filter.
- Năm sự cố thật và cách điều tra.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Cache-aside | Ứng dụng đọc cache, miss thì nạp từ database và ghi vào cache | `@Cacheable` |
| Invalidation | Làm mất hiệu lực cache khi dữ liệu gốc đổi | `DEL catalog:product:1001` |
| Stale data | Dữ liệu trong cache cũ hơn database | Giá 199.000 thay vì 149.000 |
| Stampede (dogpile) | Nhiều request cùng miss một key và cùng nạp lại | 30.000 truy vấn cùng lúc |
| Penetration | Truy vấn dữ liệu không tồn tại, không bao giờ trúng cache | Bot quét id ngẫu nhiên |
| Avalanche | Rất nhiều key mất cùng lúc (hết hạn đồng loạt hoặc Redis mất dữ liệu) | Sau restart Redis |
| TTL jitter | Cộng thêm độ lệch ngẫu nhiên vào TTL | 600 giây ± 60 giây |
| Logical expire | Value mang thời điểm "nên làm mới", key thật sống lâu hơn | Trả dữ liệu cũ trong lúc nạp lại |
| Bloom filter | Cấu trúc xác suất trả lời "chắc chắn không có" hoặc "có thể có" | Lọc id không tồn tại |

Mô hình tư duy: cache là **bản sao có hạn sử dụng**. Mọi kỹ thuật trong bài trả lời một trong ba câu: bản sao sai thì sai bao lâu (nhất quán), bản sao hết hạn thì ai đi lấy bản mới (stampede, avalanche), và thứ không tồn tại thì có được ghi nhận là "không tồn tại" không (penetration).

## 3. Cơ chế hoạt động

Mục này đi qua từng vấn đề theo trình tự: ghi, đọc chen, hết hạn, không tồn tại, mất hàng loạt.

### 3.1 Đường ghi: vì sao xoá chứ không cập nhật cache

Khi giá đổi, có hai lựa chọn: ghi giá mới vào cache, hoặc xoá key để lần đọc sau tự nạp. Cache-aside chọn **xoá**, vì:

1. **Cập nhật đồng thời có thể đảo thứ tự:** hai request đổi giá A rồi B; database ghi theo thứ tự A, B, nhưng lệnh `SET` vào Redis có thể tới theo thứ tự B, A (thread bị dừng, retry). Cache giữ giá A mãi mãi, còn database là B. Xoá thì thứ tự không quan trọng.
2. **Value cache thường là kết quả tổng hợp:** trang sản phẩm gộp giá, tồn kho, khuyến mãi. Đường ghi giá không nên phải biết cách dựng lại cả trang.
3. **Không lãng phí:** dữ liệu ít được đọc không cần dựng lại sau mỗi lần ghi.

Thứ tự đúng là **cập nhật database, commit, rồi xoá cache**. Xoá trước khi ghi database tạo khe hở lớn: giữa lúc xoá và lúc commit, một request đọc sẽ nạp giá cũ từ database và ghi lại vào cache. Xoá trong transaction nhưng **trước commit** cũng có khe hở tương tự (mục 4.2).

**Hệ quả thực tế:** đường ghi chỉ có một việc với cache: xoá key, sau khi commit. Việc dựng lại để đường đọc làm.

### 3.2 Race condition: request đọc ghi lại giá cũ

Ngay cả khi xoá đúng sau commit, vẫn còn một khe hở hẹp. Sơ đồ dưới cho thấy nó xảy ra thế nào với hai request:

```flow
title: Khe hở của cache-aside: request đọc ghi giá cũ vào cache sau khi đã xoá
actors: Request đọc, Redis, PostgreSQL, Request đổi giá
Request đọc -> Redis: GET catalog:product:1001 | Key vừa hết hạn: miss.
Request đọc -> PostgreSQL: SELECT ... WHERE id = 1001 | Đọc được giá 199.000.
note Request đọc: thread bị dừng: GC pause hoặc CPU bận
Request đổi giá -> PostgreSQL: UPDATE price = 149000, COMMIT | Database đã có giá mới.
Request đổi giá -> Redis: DEL catalog:product:1001 | Xoá đúng sau commit; lúc này key không tồn tại.
Request đọc -> Redis: SET catalog:product:1001 {price 199000} EX 1800 | Ghi giá cũ đã đọc từ trước.
Redis --> Request đọc: OK | Cache sai tới khi hết TTL: 30 phút.
note: Cần đủ ba điều kiện cùng lúc: miss, đọc trước khi ghi commit, và SET sau khi DEL
```

Khe hở này hiếm (cần miss đúng lúc và thread đọc chậm hơn cả lần ghi), nhưng với hàng triệu request mỗi ngày, hiếm nghĩa là vài lần mỗi tuần. Các cách thu hẹp, từ đơn giản tới chặt chẽ:

1. **TTL hợp lý:** giới hạn thời gian sai tối đa. Đây là lưới an toàn bắt buộc.
2. **Xoá lần hai sau một khoảng trễ** (delayed double delete): xoá ngay sau commit, rồi xoá lại sau 500 ms–1 giây (qua job trễ hoặc message). Bắt được hầu hết trường hợp thread đọc chậm vài trăm ms.
3. **Ghi có điều kiện theo phiên bản:** value cache chứa `version` (cột `updated_at` hoặc số phiên bản tăng dần ở database); khi ghi vào cache, dùng Lua chỉ ghi nếu version mới hơn version đang có, và khi xoá thì ghi một "dấu mộ" chứa version mới trong thời gian ngắn thay vì xoá hẳn. Chặt nhất, nhưng phức tạp hơn (bài 2.3 có mẫu Lua).
4. **Xoá theo luồng thay đổi của database (CDC):** một consumer đọc thay đổi từ WAL (Debezium) và xoá cache; thứ tự xoá bám theo thứ tự commit, và việc xoá được thử lại nếu Redis lỗi.

**Hệ quả thực tế:** không có cache-aside nào nhất quán tuyệt đối; hãy chọn **thời gian sai tối đa** chấp nhận được cho từng loại dữ liệu, rồi chọn kỹ thuật tương ứng. Giá bán: TTL 10 phút cộng xoá hai lần. Mô tả sản phẩm: TTL 1 giờ là đủ.

### 3.3 Stampede: key nóng hết hạn

Khi một key được đọc hàng nghìn lần mỗi giây hết hạn, mọi request trong khoảng thời gian nạp lại (40 ms truy vấn) đều miss và đều truy vấn database. Với 30.000 request mỗi giây, 40 ms là 1.200 truy vấn giống hệt nhau. Nếu truy vấn chậm đi vì quá tải, khoảng thời gian nạp kéo dài, càng nhiều request miss, vòng xoáy tiếp diễn.

Cách phổ biến nhất là **mutex trên Redis**: chỉ một request được nạp lại. Sơ đồ dưới cho thấy luồng này:

```flow
title: Chống stampede bằng mutex: một request nạp, các request khác chờ ngắn rồi đọc lại
actors: Request A, Request B, Redis, PostgreSQL
Request A -> Redis: GET catalog:product:777 | Miss.
Request B -> Redis: GET catalog:product:777 | Cũng miss, gần như cùng lúc.
Request A -> Redis: SET lock:catalog:product:777 token-A NX PX 3000 | Lấy được khoá.
Request B -> Redis: SET lock:catalog:product:777 token-B NX PX 3000 | Trả nil: đã có người nạp.
Request A -> PostgreSQL: truy vấn sản phẩm 777 | Chỉ một truy vấn tới database.
Request B -> Request B: chờ 50 ms | Không truy vấn database.
Request A -> Redis: SET catalog:product:777 {...} EX 600 rồi xoá khoá nếu còn là token-A
Request B -> Redis: GET catalog:product:777 | Hit: dữ liệu vừa được nạp.
note: Khoá có thời hạn để request A chết giữa chừng không làm key bị khoá mãi
```

Những lựa chọn khác:

- **Làm mới sớm theo xác suất:** trước khi key hết hạn, mỗi request có một xác suất nhỏ (tăng dần khi gần hết hạn) tự nạp lại; key được làm mới trước khi kịp hết hạn. Thuật toán XFetch là một dạng có cơ sở lý thuyết.
- **Logical expire (stale-while-revalidate):** key Redis sống lâu (ví dụ 1 ngày), value chứa thời điểm `refreshAt`. Quá `refreshAt`, request vẫn nhận dữ liệu cũ ngay, đồng thời một request (có mutex) nạp lại ở nền. Không ai phải chờ, đổi lại có thể đọc dữ liệu cũ thêm vài trăm ms.
- **Gộp trong một JVM:** `@Cacheable(sync = true)` hoặc `CompletableFuture` dùng chung chỉ gộp các request **cùng instance**; 20 instance vẫn là 20 truy vấn, thường chấp nhận được và rẻ hơn mutex phân tán.

**Hệ quả thực tế:** với key nóng (flash sale, trang chủ), dùng logical expire hoặc làm mới sớm để key không bao giờ thật sự trống; mutex là lớp bảo vệ khi key đã trống.

### 3.4 Penetration: truy vấn thứ không tồn tại

Cache-aside chỉ ghi vào cache khi database có kết quả. Request cho id không tồn tại luôn miss, luôn truy vấn database. Bot gửi 5.000 id ngẫu nhiên mỗi giây là 5.000 truy vấn mỗi giây xuyên thẳng qua cache.

Ba lớp phòng chống:

1. **Kiểm tra đầu vào:** id ngoài khoảng hợp lệ, sai định dạng thì từ chối ngay ở API.
2. **Cache giá trị rỗng:** ghi một giá trị đặc biệt ("không tồn tại") với TTL ngắn (30–60 giây). Lần hỏi lại id đó trúng cache. Nhược điểm: bot dùng id luôn mới thì vẫn xuyên qua, và mỗi id tạo một key, nên TTL phải ngắn.
3. **Bloom filter:** tập hợp mọi id hợp lệ được nạp vào một Bloom filter (trên Redis 8 với lệnh `BF.ADD`/`BF.EXISTS`, Redisson `RBloomFilter`, hoặc trong bộ nhớ ứng dụng). Bloom filter trả lời "chắc chắn không có" (không cần hỏi database) hoặc "có thể có" (tỉ lệ dương tính giả cấu hình được, ví dụ 1%). Không xoá được phần tử khỏi Bloom filter chuẩn, nên phải dựng lại định kỳ nếu id bị xoá nhiều.

Lớp cuối cùng là **rate limit** theo IP hoặc client (bài `distributed-rate-limiter`).

**Hệ quả thực tế:** đo tỉ lệ miss theo endpoint; một endpoint có miss gần 100% với database có kết quả rỗng là dấu hiệu penetration.

### 3.5 Avalanche: rất nhiều key mất cùng lúc

Avalanche có hai nguồn:

1. **Hết hạn đồng loạt:** job nạp sẵn 50.000 sản phẩm lúc 8 giờ với cùng TTL 1 giờ; 9 giờ chúng hết hạn cùng lúc. Sửa bằng **TTL jitter**: TTL = giá trị gốc + ngẫu nhiên trong ±10%.
2. **Redis mất dữ liệu hoặc không truy cập được:** restart không persistence, failover sang replica rỗng, flush nhầm. Cache trống hoàn toàn, database nhận toàn bộ tải đọc. Không có kỹ thuật nào trong Redis chữa được; cần bảo vệ ở database và ứng dụng: giới hạn số truy vấn đồng thời tới database (bulkhead), cache tầng hai trong JVM giữ một phần tải, khởi động có kiểm soát (warm-up các key nóng trước khi nhận toàn bộ lưu lượng), và bộ ngắt mạch trả dữ liệu dự phòng thay vì để database sập. Bài 4.3 có post-mortem chi tiết.

**Hệ quả thực tế:** câu hỏi bắt buộc khi thiết kế cache: "nếu Redis trống hoàn toàn trong 5 phút, database có sống không?". Nếu không, Redis đã là một phụ thuộc quan trọng như database, cần replication, persistence, và đường lui.

### 3.6 Cache hai tầng

Với dữ liệu cực nóng, **cache hai tầng** đặt Caffeine trong JVM trước Redis: tầng 1 TTL rất ngắn (5–30 giây), tầng 2 là Redis. 20 instance có 20 bản tầng 1 lệch nhau, nên khi dữ liệu đổi cần thông báo xoá tới mọi instance (Redis Pub/Sub; thông báo có thể mất nên TTL ngắn là lưới an toàn). Redis 6 còn có **client-side caching** (`CLIENT TRACKING`), server tự báo khi key đã đọc bị đổi.

**Hệ quả thực tế:** chỉ thêm tầng 1 cho số ít key nóng chấp nhận lệch vài giây.

## 4. Sử dụng trong thực tế

Mục này hiện thực các kỹ thuật trên cho service catalog của ShopNow (Spring Boot 3, `StringRedisTemplate` và `RedisTemplate<String, ProductView>` từ bài 1.3).

### 4.1 Cache-aside tường minh với TTL jitter

`@Cacheable` tiện nhưng không cho kiểm soát TTL từng key hay mutex. Service dưới viết cache-aside tường minh:

```java
@Service
public class ProductQueryService {
    private static final Duration BASE_TTL = Duration.ofMinutes(10);
    private final RedisTemplate<String, ProductView> cache;
    private final ProductRepository repository;

    public ProductQueryService(RedisTemplate<String, ProductView> cache, ProductRepository repository) {
        this.cache = cache;
        this.repository = repository;
    }

    public ProductView getProduct(long id) {
        String key = "catalog:product:" + id;
        ProductView cached = cache.opsForValue().get(key);
        if (cached != null) return cached;

        ProductView fresh = repository.findView(id).orElseThrow(() -> new ProductNotFoundException(id));
        cache.opsForValue().set(key, fresh, withJitter(BASE_TTL));
        return fresh;
    }

    static Duration withJitter(Duration base) {
        long jitter = ThreadLocalRandom.current().nextLong(-base.toSeconds() / 10, base.toSeconds() / 10 + 1);
        return base.plusSeconds(jitter);   // 10 phút ± 1 phút
    }
}
```

Điểm quyết định: jitter ±10% làm 50.000 key nạp cùng lúc hết hạn rải rác trong 2 phút thay vì cùng một giây. Lỗi Redis ở `get` nên được bắt và coi như miss (bọc trong try-catch hoặc dùng `CacheErrorHandler` nếu đi qua Spring Cache), để Redis lỗi không làm hỏng API.

### 4.2 Xoá cache sau commit

Đổi giá cần xoá cache **sau khi transaction commit**. Cách tường minh là phát sự kiện trong transaction và xoá trong listener `AFTER_COMMIT`:

```java
@Service
public class PriceService {
    private final ProductRepository repository;
    private final ApplicationEventPublisher events;

    public PriceService(ProductRepository repository, ApplicationEventPublisher events) {
        this.repository = repository;
        this.events = events;
    }

    @Transactional
    public void changePrice(long productId, long newPriceVnd) {
        repository.updatePrice(productId, newPriceVnd);
        events.publishEvent(new ProductChanged(productId));   // chưa xoá cache ở đây
    }
}

@Component
class ProductCacheInvalidator {
    private final StringRedisTemplate redis;
    private final TaskScheduler scheduler;

    ProductCacheInvalidator(StringRedisTemplate redis, TaskScheduler scheduler) {
        this.redis = redis;
        this.scheduler = scheduler;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void on(ProductChanged event) {
        String key = "catalog:product:" + event.productId();
        redis.unlink(key);                                                   // lần 1: ngay sau commit
        scheduler.schedule(() -> redis.unlink(key), Instant.now().plusSeconds(1)); // lần 2: bắt request đọc chậm
    }
}
```

Nếu dùng `@CacheEvict`, cấu hình `RedisCacheManager.builder(factory).transactionAware()` để các thao tác put/evict trong transaction được hoãn tới sau commit. Lần xoá thứ hai được lập lịch trong bộ nhớ, nên mất nếu instance tắt trong 1 giây đó; TTL vẫn là lưới an toàn. Để đảm bảo xoá cả khi Redis đang lỗi đúng lúc commit, đưa yêu cầu xoá qua outbox hoặc dùng CDC (mục 3.2).

### 4.3 Mutex chống stampede

Đoạn code dưới thêm mutex vào đường đọc. Để ý ba điểm: khoá có thời hạn (`PX`), token ngẫu nhiên để chỉ chủ khoá được xoá, và số lần chờ có giới hạn.

```java
private static final RedisScript<Long> UNLOCK = RedisScript.of(
    "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
    Long.class);

public ProductView getProductProtected(long id) throws InterruptedException {
    String key = "catalog:product:" + id;
    String lockKey = "lock:" + key;
    for (int attempt = 0; attempt < 20; attempt++) {
        ProductView cached = cache.opsForValue().get(key);
        if (cached != null) return cached;

        String token = UUID.randomUUID().toString();
        Boolean locked = redis.opsForValue().setIfAbsent(lockKey, token, Duration.ofSeconds(3));
        if (Boolean.TRUE.equals(locked)) {
            try {
                ProductView fresh = repository.findView(id).orElseThrow(() -> new ProductNotFoundException(id));
                cache.opsForValue().set(key, fresh, withJitter(BASE_TTL));
                return fresh;
            } finally {
                redis.execute(UNLOCK, List.of(lockKey), token);
            }
        }
        Thread.sleep(50);   // người khác đang nạp: chờ rồi đọc lại
    }
    return repository.findView(id).orElseThrow(() -> new ProductNotFoundException(id)); // hết kiên nhẫn
}
```

Các quyết định: thời hạn khoá 3 giây lớn hơn nhiều thời gian truy vấn bình thường (40 ms) nhưng đủ ngắn để tự giải phóng nếu instance chết; 20 lần × 50 ms = tối đa 1 giây chờ, sau đó đọc thẳng database thay vì lỗi; xoá khoá bằng Lua so sánh token để không xoá nhầm khoá của request khác nếu mình đã quá hạn (vì sao phải nguyên tử, xem bài 2.3 và `redis-distributed-lock`). Chỉ áp dụng mutex cho endpoint có key nóng; với dữ liệu bình thường, chi phí thêm 1–2 lệnh Redis mỗi miss không đáng.

### 4.4 Logical expire cho sản phẩm flash sale

Với 50 sản phẩm flash sale, ShopNow không muốn request nào phải chờ. Value được bọc kèm thời điểm làm mới:

```java
public record Cached<T>(T value, Instant refreshAt) {}

public ProductView getHotProduct(long id) {
    String key = "catalog:hot:product:" + id;
    Cached<ProductView> entry = hotCache.opsForValue().get(key);   // key thật sống 1 ngày
    if (entry == null) return getProductProtected(id);             // trống hẳn: dùng mutex

    if (Instant.now().isAfter(entry.refreshAt())) {
        String lockKey = "refresh:" + key;
        if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(lockKey, "1", Duration.ofSeconds(5)))) {
            refreshExecutor.execute(() -> {                         // nạp lại ở nền
                ProductView fresh = repository.findView(id).orElseThrow();
                hotCache.opsForValue().set(key, new Cached<>(fresh, Instant.now().plusSeconds(30)),
                                           Duration.ofDays(1));
            });
        }
    }
    return entry.value();   // luôn trả ngay, có thể cũ thêm vài trăm ms
}
```

Mỗi 30 giây đúng một request (trên cả cụm, nhờ khoá `refresh:`) kích hoạt nạp lại ở nền; mọi request khác nhận dữ liệu tức thì. `refreshExecutor` là thread pool có giới hạn để tránh dồn việc khi database chậm. Khoá `refresh:` không cần xoá: hết 5 giây tự mất, đồng thời giới hạn tần suất nạp lại.

### 4.5 Cache rỗng và Bloom filter

Cache giá trị rỗng với TTL ngắn bằng một chuỗi đánh dấu, dùng `StringRedisTemplate` để value đơn giản:

```java
private static final String NOT_FOUND = "__nf__";

public Optional<ProductView> findProduct(long id) {
    String key = "catalog:product:" + id;
    String raw = redis.opsForValue().get(key);
    if (NOT_FOUND.equals(raw)) return Optional.empty();              // biết chắc không có
    if (raw != null) return Optional.of(json.read(raw, ProductView.class));

    if (!productIdFilter.mightContain(id)) return Optional.empty();  // Bloom filter: chắc chắn không có

    Optional<ProductView> fromDb = repository.findView(id);
    redis.opsForValue().set(key, fromDb.map(json::write).orElse(NOT_FOUND),
        fromDb.isPresent() ? withJitter(BASE_TTL) : Duration.ofSeconds(60));
    return fromDb;
}
```

`productIdFilter` ở đây là Bloom filter trong bộ nhớ (ví dụ Guava `BloomFilter<Long>` dựng lúc khởi động từ bảng sản phẩm và cập nhật khi tạo sản phẩm mới). 2 triệu id với tỉ lệ dương tính giả 1% tốn khoảng 2,4 MB. Khi tạo sản phẩm mới, phải thêm vào filter **và** xoá key `NOT_FOUND` của id đó, nếu không sản phẩm mới bị báo "không tồn tại" tới 60 giây. Với nhiều instance, filter dùng chung trên Redis (Redis 8 `BF.*` hoặc Redisson) tránh mỗi instance một phiên bản.

### 4.6 Tầng một trong JVM cho trang chủ

Trang chủ đọc 20 sản phẩm nổi bật, 8.000 lần mỗi giây trên cả cụm. ShopNow thêm Caffeine trước Redis cho riêng nhóm key này, và dùng Pub/Sub để xoá tầng một khi sản phẩm đổi:

```java
private final Cache<Long, ProductView> local = Caffeine.newBuilder()
    .maximumSize(1_000)
    .expireAfterWrite(Duration.ofSeconds(10))    // lệch tối đa 10 giây nếu mất thông báo
    .build();

public ProductView getFeatured(long id) {
    return local.get(id, this::getHotProduct);    // miss tầng 1 thì đọc Redis (mục 4.4)
}

@Bean
RedisMessageListenerContainer invalidationListener(RedisConnectionFactory factory) {
    var container = new RedisMessageListenerContainer();
    container.setConnectionFactory(factory);
    container.addMessageListener((message, pattern) ->
        local.invalidate(Long.parseLong(new String(message.getBody(), StandardCharsets.UTF_8))),
        new ChannelTopic("catalog:invalidate"));
    return container;
}
```

Trong `ProductCacheInvalidator` (mục 4.2), sau khi `UNLINK` key Redis, gọi thêm `redis.convertAndSend("catalog:invalidate", productId)`. Kết quả: phần lớn lượt đọc trang chủ không rời JVM, tải lên shard Redis giữ sản phẩm nổi bật giảm mạnh. Giới hạn: instance đang mất kết nối Pub/Sub sẽ không nhận thông báo, nên `expireAfterWrite` 10 giây là bắt buộc; dữ liệu cần lệch dưới một giây thì không đặt ở tầng này.

### 4.7 Kiểm chứng

Ba phép đo ShopNow chạy trước khi bật mỗi kỹ thuật:

- **Stampede:** load test 5.000 request mỗi giây vào một sản phẩm, xoá key cache giữa chừng, đếm số truy vấn database trong 1 giây sau đó (`pg_stat_statements` hoặc metric của repository). Không có mutex: hàng trăm; có mutex: 1 mỗi instance hoặc 1 cho cả cụm.
- **Race ghi giá cũ:** test tích hợp dùng `CountDownLatch` dừng thread đọc sau khi đọc database, chạy đổi giá, rồi cho thread đọc ghi cache; xác nhận lần xoá thứ hai dọn được giá cũ.
- **Penetration:** gửi 10.000 id ngẫu nhiên, đếm truy vấn database: không bảo vệ là 10.000, có Bloom filter còn khoảng 1% số đó.

## 5. Bẫy thường gặp và sự cố

### 5.1 Giá cũ hiển thị 40 phút

- **Triệu chứng:** sau khi đổi giá, một số sản phẩm vẫn hiện giá cũ tới khi hết TTL 30 phút; không tái hiện được bằng tay.
- **Nguyên nhân:** khe hở ở mục 3.2, hoặc `@CacheEvict` chạy trước commit nên request đọc nạp lại bản cũ từ database chưa commit.
- **Phát hiện:** so sánh `updated_at` trong database với value cache; log thời điểm xoá và thời điểm `SET` của key đó.
- **Khắc phục:** xoá key thủ công; giảm TTL tạm thời.
- **Phòng ngừa:** xoá sau commit, xoá lần hai sau 1 giây, TTL phù hợp với mức sai chấp nhận được; dữ liệu nhạy cảm (giá khi thanh toán) luôn đọc từ database.

### 5.2 Key flash sale hết hạn, database 100% CPU

- **Triệu chứng:** đúng giờ mở bán, độ trễ API tăng vọt, PostgreSQL CPU 100%, `pg_stat_activity` thấy hàng trăm truy vấn giống hệt nhau.
- **Nguyên nhân:** stampede trên key nóng.
- **Phát hiện:** metric miss của cache tăng đột biến đúng lúc; truy vấn giống nhau trong `pg_stat_statements`.
- **Khắc phục:** nạp lại key bằng tay; tạm chặn tải bằng rate limit.
- **Phòng ngừa:** nạp sẵn key flash sale trước giờ mở bán với logical expire; mutex cho các key nóng còn lại; cache tầng một trong JVM vài giây.

### 5.3 Bot quét id không tồn tại

- **Triệu chứng:** tải database tăng gấp ba, tỉ lệ hit cache giảm, không có tăng trưởng người dùng tương ứng.
- **Nguyên nhân:** penetration: request với id ngẫu nhiên luôn miss.
- **Phát hiện:** log 404 tăng vọt từ một nhóm IP; truy vấn `SELECT ... WHERE id = ?` trả 0 dòng chiếm phần lớn.
- **Khắc phục:** chặn IP, rate limit.
- **Phòng ngừa:** kiểm tra đầu vào, cache rỗng TTL ngắn, Bloom filter.

### 5.4 Job nạp sẵn làm mọi key hết hạn cùng giây

- **Triệu chứng:** đúng 1 giờ sau khi deploy, database có một đợt tải ngắn rất cao; lặp lại mỗi giờ với biên độ giảm dần.
- **Nguyên nhân:** job warm-up ghi 50.000 key với cùng TTL; avalanche theo chu kỳ.
- **Phát hiện:** biểu đồ `expired_keys` (từ `INFO stats`) có đỉnh nhọn định kỳ trùng với đỉnh tải database.
- **Khắc phục:** chạy lại warm-up với TTL ngẫu nhiên.
- **Phòng ngừa:** mọi chỗ đặt TTL đi qua một hàm có jitter (mục 4.1).

### 5.5 Xoá cache thất bại im lặng

- **Triệu chứng:** thỉnh thoảng một sản phẩm giữ giá cũ tới hết TTL, trùng với các lúc Redis có độ trễ cao.
- **Nguyên nhân:** lệnh `DEL` sau commit bị timeout; lỗi bị nuốt bởi `CacheErrorHandler` (đúng cho đường đọc nhưng nguy hiểm cho đường ghi), không ai thử lại.
- **Phát hiện:** log cảnh báo của error handler có `evict` thất bại; đối chiếu với key bị sai.
- **Khắc phục:** xoá lại các key liên quan.
- **Phòng ngừa:** thao tác xoá phải được thử lại (retry có backoff, hoặc ghi yêu cầu xoá vào outbox, hoặc CDC); cảnh báo khi số lần evict thất bại lớn hơn 0.

## 6. Trade-off, so sánh và khi nào không dùng

| Vấn đề | Kỹ thuật | Chi phí | Khi nào dùng |
|---|---|---|---|
| Ghi giá cũ | TTL ngắn | Hit ratio thấp hơn | Luôn có, là lưới an toàn |
| Ghi giá cũ | Xoá hai lần | Thêm một lệnh trễ | Dữ liệu người dùng thấy và quan tâm |
| Ghi giá cũ | Version + Lua, CDC | Phức tạp, thêm hạ tầng | Dữ liệu cần sai rất ít |
| Stampede | Mutex | Request chờ, thêm lệnh Redis | Key nóng đã trống |
| Stampede | Logical expire, làm mới sớm | Dữ liệu cũ thêm chút | Key cực nóng, biết trước |
| Penetration | Cache rỗng | Nhiều key nhỏ | Mọi endpoint đọc theo id |
| Penetration | Bloom filter | Phải đồng bộ với dữ liệu | Tấn công quét quy mô lớn |
| Avalanche | Jitter, warm-up, bulkhead | Ít | Luôn nên có |

Khi nào không dùng cache: đường đi tiền (thanh toán, trừ tồn kho chính thức) đọc database; dữ liệu cá nhân hoá cao mà hit ratio thấp; hệ thống mà database đã đủ nhanh với tải hiện tại.

## 7. Góc phỏng vấn

:::interview "Cache stampede, penetration và avalanche: khác nhau thế nào và phòng chống ra sao?"
Stampede: một key nóng hết hạn, nhiều request cùng nạp lại; chống bằng mutex `SET NX PX` để một request nạp, logical expire hoặc làm mới sớm để key không bao giờ trống. Penetration: truy vấn dữ liệu không tồn tại luôn xuyên cache; chống bằng kiểm tra đầu vào, cache giá trị rỗng TTL ngắn, Bloom filter, rate limit. Avalanche: nhiều key mất cùng lúc do hết hạn đồng loạt hoặc Redis mất dữ liệu; chống bằng TTL jitter, warm-up, cache hai tầng, bulkhead và circuit breaker bảo vệ database.
:::

:::interview "Giữ cache và database nhất quán: xoá hay cập nhật cache, trước hay sau khi ghi database?"
Cập nhật database, commit, rồi xoá cache (không cập nhật, vì các lệnh `SET` đồng thời có thể tới sai thứ tự). Xoá trước commit tạo khe hở để request đọc ghi lại bản cũ. Ngay cả xoá sau commit vẫn có race hiếm: request đọc miss, đọc database bản cũ, bị dừng, rồi ghi bản cũ sau khi đã xoá. Thu hẹp bằng TTL, xoá lần hai sau khoảng trễ, ghi có điều kiện theo version bằng Lua, hoặc xoá theo CDC. Câu trả lời tốt nói rõ cache-aside không nhất quán tuyệt đối và chọn thời gian sai tối đa theo loại dữ liệu.
:::

## Key takeaways

- Đường ghi: cập nhật database, commit, rồi xoá cache; không cập nhật cache, không xoá trước commit.
- Cache-aside luôn có khe hở ghi bản cũ; giới hạn bằng TTL, xoá lần hai, version hoặc CDC.
- Stampede: mutex `SET NX PX` có token, logical expire cho key cực nóng; `sync = true` chỉ trong một JVM.
- Penetration: kiểm tra đầu vào, cache giá trị rỗng TTL ngắn, Bloom filter; avalanche: TTL jitter và bảo vệ database.
- Thao tác xoá cache phải được thử lại; lỗi đọc cache coi như miss, lỗi xoá cache không được nuốt im lặng.
