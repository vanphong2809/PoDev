---
id: art-system-design-caching
slug: system-design-caching
title: "Caching trong system design: cache-aside, invalidation, stampede và CDN"
summary: "Cache giảm độ trễ và tải database thế nào: cache-aside và các mẫu khác, TTL và eviction, làm mất hiệu lực khi dữ liệu đổi, cache stampede, khoá nóng, và cache ở CDN bằng HTTP header."
topic: system-design
subtopic: "Nền tảng"
level: basic
readTimeMin: 24
tags: [cache, cache-aside, ttl, invalidation, cache-stampede, hot-key, cdn, redis]
updatedAt: 2026-11-13
relatedQuestions: [q-system-design-10, q-system-design-11, q-system-design-12, q-system-design-23]
relatedArticles: [system-design-fundamentals, system-design-scaling-basics, system-design-consistent-hashing, system-design-news-feed, system-design-data-storage, system-design-media-storage, system-design-caching-strategies]
---

"Có hai thứ khó trong khoa học máy tính: làm mất hiệu lực cache và đặt tên." Câu đùa cũ vẫn đúng: thêm Redis trước database chỉ mất một buổi chiều, nhưng giá cũ hiển thị sau khi đã đổi giá, hàng nghìn request cùng đập vào database khi một khoá hết hạn, hay Redis đầy rồi bắt đầu từ chối ghi, mới là những thứ chiếm phần lớn thời gian sau đó. Bài này giải thích cache hoạt động thế nào và những quyết định khiến nó đúng.

## 1. Tổng quan: cache là gì và tại sao cần

Mục này trả lời: cache giải quyết vấn đề gì, đặt ở đâu trong hệ thống, và khi nào không nên dùng.

### 1.1 Vấn đề cần giải quyết

Theo ước lượng ở bài [System design nhập môn](system-design-fundamentals), trang sản phẩm của **ShopNow** chịu tới 10.000 request/giây vào đỉnh 11/11. Mỗi request đọc thông tin sản phẩm, giá, số đánh giá từ PostgreSQL bằng ba truy vấn. 30.000 truy vấn/giây vượt xa khả năng của database, dù mỗi truy vấn chỉ vài mili giây. Điều đáng chú ý: 80% request tập trung vào khoảng 200 sản phẩm đang khuyến mãi, và thông tin sản phẩm thay đổi vài lần mỗi ngày. Database đang trả lời **cùng một câu hỏi** hàng nghìn lần mỗi giây.

### 1.2 Cache là gì

**Cache** là một kho lưu tạm **bản sao** của dữ liệu ở nơi đọc nhanh hơn nguồn gốc, để những lần đọc sau không phải hỏi lại nguồn. Nguồn gốc (*source of truth*) vẫn là database; cache có thể mất bất cứ lúc nào mà không mất dữ liệu thật.

Hình dung một quầy thông tin ở sân bay. Câu hỏi "cửa ra máy bay VN123 ở đâu" được hỏi hàng trăm lần mỗi giờ. Nhân viên không gọi điện cho phòng điều hành mỗi lần; họ ghi lên tấm bảng trước mặt và đọc từ đó. Khi phòng điều hành đổi cửa, ai đó phải sửa tấm bảng, nếu quên thì khách đi nhầm cửa. Tấm bảng là cache; "ai sửa bảng, lúc nào" là bài toán invalidation.

```text
   Trình duyệt cache  ->  CDN  ->  Load balancer  ->  Service
                                                       |   \
                                       cache trong JVM  |    Redis (cache dùng chung)
                                         (Caffeine)     |
                                                    PostgreSQL (nguồn gốc)
```

Cache có ở nhiều tầng: trình duyệt (theo HTTP header), CDN, cache trong bộ nhớ của từng instance (Caffeine), cache dùng chung giữa các instance (Redis), và cả buffer pool bên trong database.

### 1.3 Dùng để làm gì

- **Giảm độ trễ**: đọc Redis dưới 1 ms thay vì truy vấn vài chục ms; đọc cache trong JVM tính bằng micro giây.
- **Giảm tải nguồn gốc**: database chỉ nhận phần trượt cache.
- **Lưu kết quả tính toán đắt**: bảng xếp hạng sản phẩm bán chạy, kết quả gọi API báo giá vận chuyển.
- **Đỡ đỉnh tải**: CDN hấp thụ phần lớn traffic ảnh và trang tĩnh trong đợt khuyến mãi.

### 1.4 Vì sao dùng cache (và khi nào không)

| Đặc điểm dữ liệu | Cache có lợi? |
|---|---|
| Đọc nhiều, ghi ít (sản phẩm, danh mục) | Rất lợi |
| Nhiều request đọc cùng một khoá | Rất lợi |
| Chấp nhận cũ vài giây tới vài phút | Có |
| Mỗi request đọc một khoá khác nhau, hiếm khi lặp lại | Ít lợi: tỉ lệ trúng thấp |
| Phải luôn chính xác tuyệt đối (số dư ví khi trừ tiền) | Không: đọc từ nguồn gốc |
| Ghi nhiều hơn đọc | Thường không |

**Cái giá của cache:** dữ liệu có thể cũ; thêm một hệ thống phải vận hành; thêm logic invalidation dễ sai; và khi cache trống (vừa khởi động, vừa xoá) database phải chịu toàn bộ tải. Đừng thêm cache trước khi truy vấn đã được tối ưu (index đúng, không N+1): cache che vấn đề chứ không sửa nó.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [System design nhập môn](system-design-fundamentals) (độ trễ của các thành phần, ước lượng tải).

- **Mục 2**: thuật ngữ (hit, miss, TTL, eviction, stampede...).
- **Mục 3**: cache-aside đọc và ghi; các mẫu khác; TTL và eviction; stampede và khoá nóng; cache bằng HTTP header và CDN.
- **Mục 4**: cache sản phẩm của ShopNow bằng Spring Cache và Redis, xoá cache sau commit, chống stampede, header cho CDN, đo tỉ lệ trúng.
- **Mục 5–6**: các bẫy; chọn mẫu cache.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn cài được cache-aside đúng thứ tự cập nhật, chọn được TTL, và giải thích được cách chống cache stampede.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Cache hit / miss** | Tìm thấy / không tìm thấy dữ liệu trong cache | Hit: trả ngay; miss: hỏi database |
| **Hit ratio** | Tỉ lệ lần đọc trúng cache | 95% |
| **TTL** | Thời gian sống của một mục cache | Sản phẩm: 5 phút |
| **Eviction** | Cache bỏ bớt mục khi đầy | LRU: bỏ mục lâu nhất chưa dùng |
| **Invalidation** | Xoá hoặc cập nhật mục cache khi dữ liệu gốc đổi | Xoá `product:101` sau khi đổi giá |
| **Cache-aside** | Ứng dụng tự đọc cache, trượt thì đọc nguồn rồi ghi vào cache | Mẫu phổ biến nhất |
| **Cache stampede** | Nhiều request cùng trượt một khoá và cùng hỏi nguồn | Khoá sản phẩm nóng hết hạn lúc cao điểm |
| **Hot key** | Một khoá nhận lượng truy cập rất lớn | Sản phẩm flash sale |
| **CDN** | Cache đặt gần người dùng cho nội dung HTTP | Ảnh, JS, CSS, trang tĩnh |
| **Cache-Control** | HTTP header quy định ai được cache và trong bao lâu | `public, max-age=86400` |

**Mô hình tư duy:** cache là một **lời hứa có thời hạn** rằng bản sao còn đủ đúng. Mọi quyết định thiết kế cache là trả lời hai câu: bản sao được phép cũ **bao lâu**, và **ai** làm mới nó khi nguồn thay đổi.

## 3. Cơ chế hoạt động

Mục này đi qua đường đọc và đường ghi của cache-aside, các mẫu khác, cách cache bỏ dữ liệu, hai sự cố kinh điển, và cache ở tầng HTTP.

### 3.1 Cache-aside: đường đọc và đường ghi

Với **cache-aside** (còn gọi là *lazy loading*), ứng dụng nói chuyện với cả cache và database; cache không biết database tồn tại.

```flow
title: Cache-aside: lần đầu trượt, các lần sau trúng
actors: ProductService, Redis, PostgreSQL
ProductService -> Redis: GET product:101 | Luôn hỏi cache trước.
Redis --> ProductService: (nil) | Trượt: lần đầu, hoặc khoá đã hết hạn hay bị xoá.
ProductService -> PostgreSQL: SELECT ... WHERE id = 101 | Đọc nguồn gốc, vài ms.
PostgreSQL --> ProductService: sản phẩm 101
ProductService -> Redis: SET product:101 ... EX 300 | Ghi bản sao kèm TTL 5 phút.
note: Request sau trong 5 phút
ProductService -> Redis: GET product:101
Redis --> ProductService: dữ liệu sản phẩm | Trúng: dưới 1 ms, không chạm database.
```

**Đường ghi** là nơi dễ sai. Khi giá sản phẩm 101 đổi, có hai thứ tự:

1. **Xoá cache rồi cập nhật database**: giữa hai bước, một request đọc trượt cache, đọc **giá cũ** từ database (chưa cập nhật) và ghi giá cũ vào cache. Sau đó database có giá mới nhưng cache giữ giá cũ tới hết TTL. Khoảng thời gian giữa hai bước càng dài (transaction chậm), lỗi càng dễ xảy ra.
2. **Cập nhật database rồi xoá cache** (thứ tự được khuyên dùng): request đọc sau khi xoá sẽ trượt và đọc giá mới. Vẫn còn một khe nhỏ: request A trượt cache, đọc giá cũ từ database; **trong lúc đó** request B cập nhật database và xoá cache; rồi A mới ghi giá cũ vào cache. Khe này cần A đọc trước khi B commit nhưng ghi sau khi B xoá, rất hiếm vì ghi cache nhanh hơn ghi database nhiều. **TTL** là lưới an toàn cuối cùng: dù có sai, bản sao cũ chỉ sống tới hết TTL.

Vì sao **xoá** thay vì **ghi giá mới vào cache**? Hai request cập nhật đồng thời có thể ghi vào cache theo thứ tự ngược với thứ tự commit vào database, để cache giữ giá trị của request commit trước. Xoá thì không có thứ tự nào sai: lần đọc sau luôn lấy từ nguồn.

Hệ quả thực tế: quy tắc mặc định là "commit database, **sau đó** xoá cache, luôn có TTL". Xoá cache phải xảy ra **sau commit** (không phải trong transaction): xoá trong transaction rồi transaction kéo dài, một request đọc chen vào giữa sẽ nạp lại giá cũ chưa commit thay đổi (mục 4.2).

### 3.2 Các mẫu cache khác

| Mẫu | Đọc | Ghi | Ưu | Nhược |
|---|---|---|---|---|
| **Cache-aside** | Ứng dụng đọc cache, trượt thì đọc DB và ghi cache | Ứng dụng ghi DB rồi xoá cache | Đơn giản, cache hỏng thì vẫn đọc DB được | Lần đầu luôn trượt; logic nằm trong ứng dụng |
| **Read-through** | Ứng dụng chỉ hỏi cache; cache tự tải từ DB khi trượt | Như cache-aside | Logic tải tập trung | Cần thư viện cache hỗ trợ (Caffeine `LoadingCache`) |
| **Write-through** | Như read-through | Ghi qua cache, cache ghi DB ngay | Cache luôn có dữ liệu mới | Mỗi lần ghi chậm hơn; cache chứa cả dữ liệu ít đọc |
| **Write-behind** | Như read-through | Ghi vào cache, cache ghi DB **sau** theo lô | Ghi rất nhanh | Cache chết trước khi ghi xuống DB là **mất dữ liệu** |
| **Refresh-ahead** | Như read-through | | Mục sắp hết hạn được tải lại trước khi hết | Tải lại cả mục không ai cần nữa |

Write-behind hấp dẫn về tốc độ nhưng biến cache thành nơi giữ dữ liệu chưa bền, nên hiếm khi hợp với dữ liệu nghiệp vụ như đơn hàng; nó hợp với số liệu chấp nhận mất một phần (đếm lượt xem).

### 3.3 TTL và eviction: cache bỏ dữ liệu thế nào

Mục cache rời đi theo hai đường:

1. **Hết hạn (TTL)**: Redis không quét mọi khoá để xoá đúng lúc; nó kết hợp **xoá lười** (khoá hết hạn bị xoá khi có người đọc nó) và **xoá chủ động** định kỳ trên một mẫu ngẫu nhiên các khoá có TTL. Khoá hết hạn không bao giờ được trả về, nhưng có thể còn chiếm bộ nhớ một lúc.
2. **Bị đẩy ra khi đầy (eviction)**: khi bộ nhớ chạm `maxmemory`, Redis làm theo `maxmemory-policy`. Mặc định là `noeviction`: **từ chối mọi lệnh ghi mới** với lỗi, phù hợp khi Redis là kho dữ liệu, sai khi Redis là cache. Với cache, đặt `allkeys-lru` (bỏ khoá ít dùng gần đây nhất) hoặc `allkeys-lfu` (bỏ khoá ít được dùng nhất, Redis 4.0+). Các chính sách `volatile-*` chỉ bỏ khoá có TTL.

Chọn TTL là cân bằng giữa **độ cũ chấp nhận được** và **tỉ lệ trúng**:

- TTL dài: trúng nhiều, database nhẹ, nhưng dữ liệu cũ lâu nếu invalidation hỏng.
- TTL ngắn: luôn khá mới, nhưng trượt nhiều hơn.
- Có invalidation chủ động (mục 3.1) thì TTL chỉ là lưới an toàn, đặt dài được (vài phút tới vài giờ); không có invalidation thì TTL **chính là** độ cũ tối đa, phải bằng đúng yêu cầu nghiệp vụ ("giá không cũ quá 1 phút" thì TTL 1 phút).

Hệ quả thực tế: cache Redis phải có `maxmemory` và chính sách eviction phù hợp, và mọi khoá cache phải có TTL. Một khoá không TTL quên xoá là một rò rỉ bộ nhớ vĩnh viễn và một nguồn dữ liệu cũ vĩnh viễn.

### 3.4 Cache stampede và khoá nóng

Hai sự cố xuất hiện đúng lúc tải cao nhất.

**Cache stampede** (*thundering herd*): khoá của một sản phẩm đang flash sale hết hạn. Trong vài mili giây trước khi có ai kịp nạp lại, hàng nghìn request cùng trượt và cùng truy vấn database cho **cùng một** sản phẩm.

```flow
title: Cache stampede và cách chỉ cho một request nạp lại
actors: Request 1, Request 2..1000, Redis, PostgreSQL
Request 1 -> Redis: GET product:101 | Khoá vừa hết hạn lúc 20:00:00.
Request 2..1000 -> Redis: GET product:101 | Cùng mili giây đó, 999 request khác.
Redis --> Request 2..1000: (nil) cho tất cả | Không có cơ chế gì, cả 1.000 request sẽ cùng hỏi database.
Request 1 -> Redis: SET lock:product:101 NX EX 5 | Cách sửa: chỉ request lấy được khoá mới nạp lại.
Redis --> Request 1: OK (giành được khoá)
Request 2..1000 -> Redis: SET lock:product:101 NX | Các request khác không giành được khoá.
Request 2..1000 -> Request 2..1000: chờ ngắn rồi đọc lại cache, hoặc trả bản cũ | Không request nào trong số này chạm database.
Request 1 -> PostgreSQL: SELECT sản phẩm 101 | Đúng một truy vấn.
Request 1 -> Redis: SET product:101 ... EX 300 rồi xoá khoá
```

Các cách phòng tránh, thường dùng kết hợp:

1. **Chỉ một người nạp** (*single-flight*): khoá như sơ đồ trên (trong Redis cho cả cụm, hoặc trong JVM cho từng instance, mục 4.3).
2. **TTL có dao động** (*jitter*): đặt TTL 300 ± 30 giây thay vì đúng 300, để các khoá nạp cùng lúc (sau khởi động, sau xoá hàng loạt) không cùng hết hạn một lúc.
3. **Làm mới sớm**: mục còn 10% thời gian sống thì một request nền làm mới trước, trong khi các request khác vẫn đọc bản hiện tại.
4. **Trả bản cũ khi đang nạp** (*stale-while-revalidate*): giữ bản cũ thêm một lúc sau hạn mềm, phục vụ nó trong lúc một request nạp bản mới.

**Khoá nóng** (*hot key*): khoá không hết hạn, nhưng một khoá nhận 50.000 lần đọc mỗi giây. Redis xử lý lệnh trên một luồng chính, và trong Redis Cluster mỗi khoá chỉ nằm trên **một** node; một khoá quá nóng làm node đó bão hoà trong khi các node khác rảnh. Cách xử lý: thêm tầng **cache cục bộ** trong JVM (Caffeine) với TTL rất ngắn (vài giây) cho khoá nóng, để mỗi instance chỉ hỏi Redis vài lần mỗi giây; hoặc nhân bản khoá thành nhiều bản (`product:101:1` … `product:101:8`) và đọc ngẫu nhiên một bản.

### 3.5 Cache ở tầng HTTP: trình duyệt và CDN

Trình duyệt và CDN cache theo **HTTP header** do máy chủ gốc trả về:

1. **`Cache-Control: public, max-age=31536000, immutable`**: ai cũng được cache (kể cả CDN), trong một năm, và không cần hỏi lại. Dùng cho file có **tên chứa phiên bản** (`app.3f9a1c.js`, `tai-nghe-x.v7.webp`): đổi nội dung là đổi tên, nên không bao giờ phải xoá cache.
2. **`Cache-Control: public, max-age=60, s-maxage=300`**: trình duyệt cache 60 giây, CDN (`s-maxage` áp cho cache dùng chung) cache 5 phút. Dùng cho trang sản phẩm chấp nhận cũ vài phút.
3. **`Cache-Control: private, no-store`**: không ai được lưu. Dùng cho dữ liệu cá nhân (giỏ hàng, đơn hàng của tôi); CDN cache nhầm trang cá nhân là lộ dữ liệu khách này cho khách khác.
4. **`ETag` và `If-None-Match`**: hết hạn rồi thì client hỏi lại kèm ETag; nếu không đổi, máy chủ trả **304 Not Modified** không kèm nội dung, tiết kiệm băng thông.

Khi một trang đã nằm trên CDN mà cần đổi gấp (giá sai), dùng **purge** (xoá theo URL hoặc theo nhãn) qua API của CDN; mất từ vài giây tới vài phút để lan tới mọi máy chủ biên.

Hệ quả thực tế: phần lớn băng thông của một trang thương mại điện tử là ảnh và file tĩnh; đặt chúng sau CDN với tên có phiên bản và `max-age` dài giảm tải máy chủ gốc nhiều hơn bất kỳ tối ưu nào trong code.

## 4. Sử dụng trong thực tế

Phần này thêm cache cho trang sản phẩm của ShopNow, xử lý đúng việc xoá cache khi đổi giá, chống stampede, đặt header cho CDN và đo hiệu quả.

### 4.1 Cache-aside bằng Spring Cache và Redis

Spring Cache cài cache-aside bằng annotation: method `@Cacheable` được gọi qua proxy; proxy hỏi cache trước, trượt mới chạy method thật và lưu kết quả.

```yaml
spring:
  cache:
    type: redis
    redis:
      time-to-live: 5m              # mọi mục cache có TTL, không khoá nào sống mãi
      key-prefix: "shopnow:v3:"     # đổi tiền tố khi đổi cấu trúc dữ liệu cache
  data:
    redis:
      host: redis.shopnow.internal
```

```java
@Configuration
@EnableCaching
class CacheConfig {
    @Bean
    RedisCacheManagerBuilderCustomizer jsonValues() {
        return builder -> builder.cacheDefaults(RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(Duration.ofMinutes(5))
                .serializeValuesWith(RedisSerializationContext.SerializationPair
                        .fromSerializer(new GenericJackson2JsonRedisSerializer())));   // JSON, không dùng Java serialization
    }
}

@Service
public class ProductQueryService {
    private final ProductRepository products;

    public ProductQueryService(ProductRepository products) { this.products = products; }

    @Cacheable(cacheNames = "product", key = "#id")
    public ProductView get(long id) {
        return products.findView(id).orElseThrow(() -> new ProductNotFoundException(id));
    }
}
```

Các điểm quyết định:

1. **Cache `ProductView` (DTO nhỏ), không cache entity JPA**: entity có quan hệ lazy và trạng thái của persistence context, serialize ra JSON vừa nặng vừa dễ lỗi.
2. **JSON thay vì Java serialization**: đọc được bằng `redis-cli` khi gỡ lỗi, và đổi class không làm hỏng toàn bộ cache cũ một cách khó hiểu.
3. **Tiền tố có phiên bản** (`v3`): khi cấu trúc `ProductView` đổi, tăng phiên bản để bản deploy mới không đọc phải dữ liệu định dạng cũ.
4. **Exception không được cache**: sản phẩm không tồn tại ném lỗi, không lưu gì. Nếu bị tấn công bằng hàng loạt id không tồn tại (mỗi lần đều trượt và hỏi database), cân nhắc cache cả kết quả "không tồn tại" với TTL ngắn.
5. **Lời gọi phải đi qua proxy**: gọi `this.get(id)` từ chính `ProductQueryService` bỏ qua cache (bài [AOP và proxy](spring-aop-proxy)).

### 4.2 Xoá cache sau khi commit

Đổi giá trong một transaction, rồi xoá cache. `@CacheEvict` trên method `@Transactional` xoá cache **trong lúc** transaction còn mở: một request đọc chen vào sau khi xoá nhưng trước khi commit sẽ đọc giá cũ từ database và nạp lại vào cache (mục 3.1). Xoá **sau commit** bằng sự kiện:

```java
public record ProductChanged(long productId) {}

@Service
public class ProductAdminService {
    private final ProductRepository products;
    private final ApplicationEventPublisher events;

    @Transactional
    public void changePrice(long id, long newPrice) {
        products.updatePrice(id, newPrice);
        events.publishEvent(new ProductChanged(id));         // chưa xử lý ngay
    }
}

@Component
class ProductCacheInvalidator {
    private final CacheManager caches;
    ProductCacheInvalidator(CacheManager caches) { this.caches = caches; }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onChanged(ProductChanged e) {
        Cache cache = caches.getCache("product");
        if (cache != null) cache.evict(e.productId());       // chỉ xoá khi thay đổi đã thật sự được ghi
    }
}
```

Các điểm quyết định:

1. **`AFTER_COMMIT`**: transaction rollback thì không xoá gì, đúng vì giá không đổi.
2. **Nếu lệnh xoá thất bại** (Redis chập chờn đúng lúc đó), cache giữ giá cũ tới hết TTL 5 phút. Chấp nhận được với yêu cầu "giá không cũ quá vài phút"; với dữ liệu nhạy cảm hơn, đưa lệnh xoá vào outbox để thử lại (bài [Saga và outbox](system-design-saga-outbox)).
3. **Nhiều cache phụ thuộc cùng dữ liệu** (trang sản phẩm, danh sách theo danh mục, kết quả tìm kiếm): một sự kiện `ProductChanged` cho nhiều listener, mỗi listener xoá cache của mình.

Kiểm chứng bằng test tích hợp với Redis thật (Testcontainers): đọc sản phẩm (nạp cache), đổi giá, đọc lại, khẳng định giá mới; và một test làm `changePrice` rollback, khẳng định cache **không** bị xoá.

### 4.3 Chống stampede và khoá nóng với hai tầng cache

Sản phẩm flash sale đọc 20.000 lần/giây. Hai thay đổi:

```java
@Cacheable(cacheNames = "product", key = "#id", sync = true)   // trong mỗi JVM: một luồng nạp, các luồng khác chờ
public ProductView get(long id) { ... }
```

`sync = true` khiến Spring đồng bộ việc nạp **theo từng khoá trong một instance**: 500 luồng của cùng instance trượt cùng khoá thì chỉ một luồng chạy method, các luồng khác chờ kết quả. Với 20 instance, database nhận tối đa 20 truy vấn thay vì hàng nghìn. Muốn chỉ đúng một truy vấn cho cả cụm, dùng khoá trong Redis như sơ đồ ở mục 3.4.

Cho khoá nóng, thêm tầng cache cục bộ trước Redis, TTL ngắn và dao động:

```java
private final Cache<Long, ProductView> local = Caffeine.newBuilder()
        .maximumSize(10_000)
        .expireAfterWrite(Duration.ofSeconds(3))     // cũ tối đa 3 giây so với Redis
        .build();

public ProductView getHot(long id) {
    return local.get(id, k -> productQueryService.get(k));    // trượt cục bộ mới hỏi Redis (qua @Cacheable)
}
```

Với 20 instance, Redis nhận tối đa khoảng 20 / 3 ≈ 7 lần đọc mỗi giây cho khoá nóng nhất, thay vì 20.000. Đổi lại: sau khi đổi giá, mỗi instance có thể hiển thị giá cũ thêm tối đa 3 giây; xoá sau commit ở mục 4.2 chỉ xoá Redis, không xoá được cache trong JVM của các instance khác (muốn xoá cả tầng cục bộ thì phát thông báo qua Redis pub/sub cho mọi instance).

Đặt TTL có dao động khi ghi Redis bằng tay: `redis.opsForValue().set(key, value, Duration.ofSeconds(300 + ThreadLocalRandom.current().nextInt(60)))`.

### 4.4 Header cho trình duyệt và CDN

Ảnh sản phẩm và file tĩnh có tên chứa phiên bản; trang chi tiết sản phẩm chấp nhận cũ vài phút; API giỏ hàng tuyệt đối không được cache dùng chung:

```java
@GetMapping("/api/products/{id}")
ResponseEntity<ProductView> product(@PathVariable long id, WebRequest request) {
    ProductView view = productQueryService.get(id);
    String etag = "\"" + view.version() + "\"";
    if (request.checkNotModified(etag)) {
        return null;                                            // Spring trả 304, không có body
    }
    return ResponseEntity.ok()
            .cacheControl(CacheControl.maxAge(Duration.ofMinutes(1))
                                      .sMaxAge(Duration.ofMinutes(5))
                                      .cachePublic())
            .eTag(etag)
            .body(view);
}

@GetMapping("/api/cart")
ResponseEntity<CartView> cart(Principal user) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(carts.of(user));
}
```

Các điểm quyết định:

1. **ETag lấy từ phiên bản dữ liệu** (cột `version`), không băm cả nội dung ở mỗi request.
2. **`s-maxage` dài hơn `max-age`**: CDN giữ lâu hơn trình duyệt, vì purge được CDN khi cần, còn cache trong trình duyệt của khách thì không xoá được từ xa.
3. **Endpoint cá nhân luôn `no-store, private`**; kiểm tra lại cấu hình CDN để nó không cache theo đường dẫn bất kể header.

Kiểm chứng bằng `curl -I`: phản hồi có `Cache-Control` đúng; gửi lại kèm `If-None-Match` phải nhận `304`.

### 4.5 Đo hiệu quả cache

Cache không đo là cache không biết có giúp gì không. Hai nguồn số liệu:

```bash
redis-cli INFO stats | grep -E 'keyspace_hits|keyspace_misses|evicted_keys'
# keyspace_hits:982341120
# keyspace_misses:51702163
# evicted_keys:0
```

Tỉ lệ trúng toàn Redis = hits / (hits + misses) ≈ 95%. `evicted_keys` tăng đều nghĩa là Redis đang đầy và bỏ bớt dữ liệu: tăng bộ nhớ hoặc rút TTL. Phía ứng dụng, bật `spring.cache.redis.enable-statistics=true` để Micrometer xuất metric `cache.gets` với tag `result=hit|miss` cho **từng** cache:

```text
sum(rate(cache_gets_total{cache="product",result="hit"}[5m]))
  / sum(rate(cache_gets_total{cache="product"}[5m]))
```

Cách đọc: tỉ lệ trúng thấp (dưới 50%) với một cache nghĩa là khoá quá cụ thể (mỗi request một khoá) hoặc TTL quá ngắn; tỉ lệ trúng tụt đột ngột cùng lúc database tăng tải là dấu hiệu cache vừa bị xoá hàng loạt hoặc Redis khởi động lại. Đặt cảnh báo cho cả hai.

## 5. Bẫy thường gặp và sự cố

### 5.1 Cache trở thành điểm hỏng duy nhất

- **Triệu chứng:** Redis khởi động lại, cả trang sản phẩm trả lỗi 500; hoặc Redis trống, database bị dội và sập theo.
- **Nguyên nhân:** code coi lỗi cache là lỗi của request; database không được thiết kế để chịu tải khi cache trống.
- **Cách sửa:** lỗi đọc cache thì đọc database (Spring có `CacheErrorHandler`); giới hạn tải tới database khi cache trống (bulkhead, bài [Resilience](system-design-resilience)); làm nóng cache cho các khoá quan trọng trước khi mở traffic.

### 5.2 Dữ liệu cũ vĩnh viễn

- **Triệu chứng:** sản phẩm đã ngừng bán vẫn hiển thị; chỉ hết khi xoá tay Redis.
- **Nguyên nhân:** khoá không có TTL và lệnh xoá cache bị bỏ sót ở một đường cập nhật (job nhập hàng loạt, sửa trực tiếp trong database).
- **Cách sửa:** mọi khoá có TTL; mọi đường ghi phát cùng một sự kiện thay đổi; quy trình sửa tay dữ liệu đi kèm lệnh xoá cache.

### 5.3 Redis đầy và từ chối ghi

- **Triệu chứng:** log có `OOM command not allowed when used memory > 'maxmemory'`.
- **Nguyên nhân:** `maxmemory-policy` để mặc định `noeviction` trên Redis dùng làm cache.
- **Cách sửa:** `allkeys-lru` hoặc `allkeys-lfu` cho Redis chỉ làm cache; tách Redis làm cache khỏi Redis lưu dữ liệu cần bền (session, hàng đợi).

:::pitfall Cache trang cá nhân trên CDN
Một header `Cache-Control: public` đặt nhầm cho trang "đơn hàng của tôi" làm CDN trả trang của khách A cho khách B. Endpoint chứa dữ liệu theo người dùng luôn `private, no-store`, và có test tự động kiểm tra header của chúng.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Tầng cache | Độ trễ | Dùng chung giữa instance | Invalidation | Hợp với |
|---|---|---|---|---|
| Trình duyệt | 0 (không gửi request) | Không | Không xoá được từ xa | File tĩnh có phiên bản |
| CDN | Vài ms (gần người dùng) | Có | Purge, mất vài giây | Ảnh, trang công khai |
| Cache trong JVM (Caffeine) | Micro giây | Không | Khó: mỗi instance một bản | Khoá nóng, dữ liệu gần như tĩnh |
| Redis | Dưới 1 ms | Có | Xoá theo khoá | Dữ liệu dùng chung, chấp nhận cũ ngắn |
| Không cache | Theo database | | Không cần | Dữ liệu phải luôn chính xác, ghi nhiều |

**Cây quyết định thu gọn:**

```text
Dữ liệu có được đọc lặp lại nhiều lần không?
  không -> không cache
  có    -> Chấp nhận cũ bao lâu?
             không chấp nhận -> đọc nguồn gốc (tối ưu truy vấn)
             vài giây tới vài phút -> Redis + TTL bằng độ cũ cho phép + xoá sau commit
             Khoá rất nóng? -> thêm cache JVM TTL ngắn
             Nội dung công khai qua HTTP? -> thêm Cache-Control cho CDN
```

## 7. Góc phỏng vấn

:::interview "Cache-aside hoạt động thế nào? Khi dữ liệu thay đổi thì xử lý cache ra sao?"
Đọc: hỏi cache, trượt thì đọc database rồi ghi vào cache với TTL. Ghi: cập nhật database, commit, rồi **xoá** khoá cache (không ghi đè). Giải thích vì sao xoá trước khi ghi database dễ nạp lại dữ liệu cũ, và TTL là lưới an toàn cho khe đua còn lại. Điểm cộng: xoá sau commit bằng sự kiện, cache không được là điểm hỏng duy nhất.
:::

:::interview "Cache stampede và hot key là gì? Phòng tránh thế nào?"
Stampede: khoá nóng hết hạn, nhiều request cùng trượt và cùng dội database; chống bằng một người nạp (khoá), TTL dao động, làm mới sớm, trả bản cũ trong lúc nạp. Hot key: một khoá quá nhiều lượt đọc làm một node Redis bão hoà; chống bằng cache cục bộ TTL ngắn hoặc nhân bản khoá. Điểm cộng: nói được cái giá (dữ liệu cũ thêm vài giây ở tầng cục bộ).
:::

## Key takeaways

- Cache là bản sao có thời hạn; nguồn gốc vẫn là database, cache mất không được làm mất dữ liệu hay làm sập hệ thống.
- Cache-aside: đọc cache, trượt thì đọc database và ghi cache; khi ghi, commit database rồi mới xoá cache, luôn có TTL.
- Redis làm cache cần `maxmemory` và chính sách `allkeys-lru` hoặc `allkeys-lfu`; mặc định `noeviction` làm Redis từ chối ghi khi đầy.
- Chống stampede bằng một người nạp, TTL dao động, làm mới sớm; khoá nóng cần thêm tầng cache cục bộ TTL ngắn.
- CDN và trình duyệt cache theo `Cache-Control`; file tĩnh dùng tên có phiên bản, dữ liệu cá nhân luôn `private, no-store`.
