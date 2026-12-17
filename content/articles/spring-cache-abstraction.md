---
id: art-spring-cache-abstraction
slug: spring-cache-abstraction
title: "Cache trong Spring: @Cacheable, @CacheEvict, Caffeine và những bẫy của proxy"
summary: "Cách dùng Spring Cache an toàn trên Java 21 / Spring Boot 3: cơ chế proxy, sinh key, chọn Caffeine hay Redis, đồng bộ evict với transaction, chống stampede, unit/integration test và checklist review PR."
topic: spring
subtopic: "Spring Boot"
level: basic
readTimeMin: 20
tags: [cache, cacheable, cache-evict, caffeine, spring-cache, ttl]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-55, q-spring-56]
relatedArticles: [spring-aop-proxy, spring-bean-scope-lifecycle]
---

Gắn một dòng `@Cacheable` lên method Spring tốn chưa tới 10 giây, nhưng chính sự tiện lợi đó lại tạo ra loạt sự cố khó chịu nhất trên production: sửa giá xong hàng giờ sau trang sản phẩm vẫn hiện giá cũ, API tồn kho bỗng văng `ClassCastException`, hay một đoạn code tính nháp vô tình đổi luôn giá gốc của mọi người dùng. Bài này đi thẳng từ các đoạn code gây bug quen thuộc tới cách cấu hình Caffeine/Redis, xoá cache đúng thời điểm commit và viết test đi qua proxy thật.

*(Đã rành cơ chế proxy của `@Cacheable`? Bạn có thể lướt nhanh Mục 1–2 và đi thẳng xuống Mục 3 để xem đồng bộ `@CacheEvict` với transaction, chuyển sang Redis, đo hit ratio và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của Spring Cache

### 1.1 Nỗi đau trong codebase thực tế

Trang sản phẩm của **ShopNow** gọi `ProductService.getProduct(id)`, mỗi lần chạy 3 câu SQL (sản phẩm, biến thể, danh mục), tốn khoảng 15 ms. Khi sản phẩm lên banner flash sale với 800 lượt xem/giây, riêng endpoint này đã dội 2.400 truy vấn/giây xuống PostgreSQL, ăn gần cạn connection pool 20 kết nối.

Đội liền thêm `spring-boot-starter-cache` và gắn nhanh `@Cacheable` như sau:

```java
// TRƯỚC KHI SỬA: 3 lỗi production nằm gọn trong 20 dòng code
@Service
public class ProductService {
    private final ProductRepository products;
    private final StockRepository stocks;

    // Lỗi 1: Không thêm Caffeine/Redis -> Spring dùng ConcurrentHashMap sống mãi, không TTL
    // Lỗi 3: Trả về entity JPA mutable; caller gọi setPrice(0) làm hỏng dữ liệu trong cache
    @Cacheable("products")
    public Product getProduct(long id) {
        return products.findWithVariants(id).orElseThrow();
    }

    // Lỗi 2: Dùng chung tên cache "products" và cùng tham số id -> trùng key, văng ClassCastException!
    @Cacheable("products")
    public Stock getStock(long id) {
        return stocks.findByProductId(id).orElseThrow();
    }
}
```

Ngay sau khi lên production, cả ba lỗi lần lượt phát nổ:
- **Giá cũ sống tới lúc restart pod:** không có **TTL** (*time to live* — thời gian hết hạn) và thiếu `@CacheEvict` trên luồng admin sửa giá; sản phẩm tăng từ 199.000 lên 249.000 đồng nhưng khách vẫn thấy giá cũ nhiều giờ liền, đồng thời heap tăng dần theo số lượng SKU.
- **`ClassCastException` ngay trên API tồn kho:** `getProduct(42)` lưu `Product` vào key `42` của cache `"products"`; lát sau `getStock(42)` đọc ra đúng object `Product` đó và ép kiểu sang `Stock`.
- **Giá sản phẩm biến thành 0 đồng cho mọi khách hàng:** một đoạn code tính thử khuyến mãi gọi `getProduct(42)` rồi gọi `product.setPriceVnd(0)` lên object nhận được, vô tình sửa thẳng bản gốc đang nằm trong bộ nhớ cache.

### 1.2 Bản chất và mô hình tư duy

**Spring Cache abstraction** tách hoàn toàn logic nghiệp vụ khỏi thư viện lưu trữ bên dưới. Bạn khai báo ý định bằng annotation (`@Cacheable`, `@CachePut`, `@CacheEvict`), còn thực tế lưu bằng **Caffeine** (trong bộ nhớ JVM), **Redis** (dùng chung qua mạng) hay `ConcurrentHashMap` được quyết định qua **`CacheManager`** (thành phần quản lý các vùng cache có tên).

Cơ chế cốt lõi giống hệt `@Transactional`: bật `@EnableCaching` khiến Spring đăng ký `CacheInterceptor` và bọc bean bằng **proxy** (xem [Spring AOP và proxy](spring-aop-proxy)). Mọi lời gọi từ bean bên ngoài đi qua proxy đều tuân theo mô hình **cache-aside** (đọc cache trước; **cache hit** thì trả ngay, **cache miss** thì gọi method thật rồi lưu kết quả).

| Annotation | Hành vi của proxy | Method thật có chạy? | Ghi chú thực chiến |
|---|---|---|---|
| `@Cacheable` | Hit trả ngay; miss chạy method rồi lưu | Chỉ khi miss | Hỗ trợ `condition`, `unless = "#result == null"`, `sync = true` |
| `@CachePut` | Chạy method rồi ghi đè kết quả vào cache | Luôn luôn | Hữu ích khi hàm ghi trả đúng DTO cần cache |
| `@CacheEvict` | Xoá 1 key (hoặc `allEntries = true` xoá cả vùng) | Luôn luôn | Mặc định xoá **sau** khi method chạy xong không ném lỗi |
| `@Caching` | Gom nhiều `@Cacheable`/`@CachePut`/`@CacheEvict` | Theo từng rule | Dùng khi một thao tác ghi làm cũ nhiều vùng cache khác nhau |

Để không bao giờ lặp lại ba lỗi của ShopNow, mỗi khi định gắn `@Cacheable`, hãy trả lời đủ ba câu hỏi sau:

```text
+-------------------------------------------------------------------+
| 1. KEY là gì?      -> Tách cacheName theo loại; key tường minh    |
| 2. GIÁ TRỊ là gì?  -> Tham chiếu (Caffeine) hay bản sao (Redis)?  |
| 3. KHI NÀO HẾT HẠN?-> maximumSize + TTL + @CacheEvict khi ghi     |
+-------------------------------------------------------------------+
   Ba lỗi ShopNow = (1) trùng key, (2) sửa tham chiếu, (3) quên TTL
```

## 2. Proxy, sinh key và Caffeine: từ code lỗi tới thiết kế an toàn

Mục này giải thích vì sao ba lỗi ở Mục 1.1 xảy ra bên trong Spring, cách thay thế bằng Caffeine có giới hạn kích thước/TTL cùng Java `record` bất biến, và cách viết test kiểm chứng proxy thật.

### 2.1 Cơ chế Proxy, `SimpleKeyGenerator` và `CacheManager` mặc định

Sơ đồ dưới đây theo dấu hai lượt xem liên tiếp sản phẩm `42` và một lần admin cập nhật giá:

```flow
title: Luồng @Cacheable (miss -> hit) và @CacheEvict qua proxy
actors: Controller, CacheProxy, Caffeine, ProductService + DB
Controller -> CacheProxy: getProduct(42) | Lượt xem đầu tiên.
CacheProxy -> Caffeine: get("products", key=42) | SimpleKeyGenerator lấy đúng tham số 42.
Caffeine --> CacheProxy: miss
CacheProxy -> ProductService + DB: gọi method thật (3 câu SQL) | Tốn khoảng 15 ms.
CacheProxy -> Caffeine: put(42, ProductView) | Lưu tham chiếu bất biến, TTL 10 phút.
Controller -> CacheProxy: getProduct(42) | Lượt xem thứ hai.
CacheProxy -> Caffeine: get("products", key=42)
Caffeine --> Controller: ProductView (hit) | Không chạy method thật, 0 câu SQL.
Controller -> CacheProxy: updatePrice(42, 249000) | Method gắn @CacheEvict.
CacheProxy -> ProductService + DB: UPDATE products SET price = 249000
CacheProxy -> Caffeine: evict("products", 42) | Xoá sau khi method thành công.
```

Bên trong `CacheInterceptor`, một lời gọi `@Cacheable` chạy đúng 6 bước:
1. Đánh giá **SpEL** (*Spring Expression Language*) ở `condition` (nếu khai báo) trên tham số đầu vào; nếu `false` thì bỏ qua cache hoàn toàn.
2. Sinh key. Không chỉ định `key`, Spring dùng `SimpleKeyGenerator`: không tham số → `SimpleKey.EMPTY`; 1 tham số → chính tham số đó (`42`); nhiều tham số → `SimpleKey(p1, p2)`. **Key mặc định không chứa tên method** — đó là lý do `getProduct(42)` và `getStock(42)` dùng chung `"products"` va thẳng vào nhau. Nếu tham số là object tự định nghĩa nhưng quên override `equals`/`hashCode`, mỗi lần gọi sinh một key mới và tỉ lệ trúng cache bằng 0.
3. Tra cache. Nếu hit, trả kết quả ngay (với kiểu trả về `Optional`, Spring tự bọc lại giá trị đã lưu thành `Optional`).
4. Nếu miss, gọi method thật. Nếu method ném exception, không lưu gì vào cache.
5. Đánh giá `unless` trên giá trị trả về (`#result`); nếu `true` thì không lưu. Từ Spring Framework 6.1, `@Cacheable` hỗ trợ cả `CompletableFuture`, `Mono`, `Flux` — Spring chỉ lưu giá trị khi tác vụ bất đồng bộ hoàn thành chứ không lưu object future.
6. Lưu kết quả vào cache. Mặc định `CaffeineCacheManager` và `ConcurrentMapCacheManager` **có lưu cả `null`** (tốt khi muốn chặn truy vấn lặp lại cho ID không tồn tại, nhưng nguy hiểm nếu `null` là kết quả tạm do lỗi gọi dịch vụ ngoài — khi đó thêm `unless = "#result == null"`).

Khi viết SpEL bằng tên tham số (`key = "#id"` hoặc `key = "#productId + ':' + #currency"`), bytecode cần cờ biên dịch `-parameters` (đã bật sẵn trong `spring-boot-starter-parent`); nếu dự án cấu hình build riêng không có cờ này, bạn có thể dùng chỉ số `#p0` / `#a0`.

Một cái bẫy âm thầm khác là cách Spring Boot tự chọn **`CacheManager`** theo thứ tự dò classpath (rút gọn): `JCache` → `Hazelcast` → `Couchbase` → `Infinispan` → **Redis** → **Caffeine** → `Cache2k` → **Simple**:

| Thư viện trên classpath | `CacheManager` Boot tự tạo | Giới hạn kích thước & TTL |
|---|---|---|
| Chỉ có `spring-boot-starter-cache` | `ConcurrentMapCacheManager` (Simple) | **Không có**: sống mãi tới khi restart, dễ OOM |
| Thêm `com.github.ben-manes.caffeine:caffeine` | `CaffeineCacheManager` | Có, cấu hình qua `spring.cache.caffeine.spec` |
| Thêm `spring-boot-starter-data-redis` | `RedisCacheManager` | Có TTL qua `spring.cache.redis.time-to-live` |

Nếu dự án có sẵn Redis cho mục đích khác (ví dụ rate limit) nhưng bạn muốn dùng Caffeine làm cache cục bộ, Boot vẫn sẽ ưu tiên chọn Redis trừ khi bạn chốt cứng `spring.cache.type: caffeine`.

### 2.2 Refactor với Caffeine, DTO bất biến và kiểm chứng bằng test

Để xử lý triệt để cả ba lỗi ban đầu của ShopNow: thêm dependency `caffeine`, khoá chặt `spring.cache.type`, đặt giới hạn bộ nhớ + TTL + `recordStats`, tách tên cache theo từng miền dữ liệu, và chỉ cache Java 21 `record` bất biến.

```yaml
spring:
  cache:
    type: caffeine                          # chốt cứng provider, không phụ thuộc thứ tự dò
    cache-names: products, categories
    caffeine:
      spec: maximumSize=10000,expireAfterWrite=10m,recordStats
```

Kích hoạt caching và tách `ProductView` bất biến (bảo vệ cả danh sách bên trong bằng `List.copyOf` để caller không thể `add`/`clear` làm hỏng dữ liệu dùng chung trong Caffeine):

```java
@Configuration
@EnableCaching
class CacheConfig {}

public record ProductView(long id, String name, long priceVnd, List<String> variantSkus) {
    public ProductView {
        variantSkus = List.copyOf(variantSkus); // bất biến hoàn toàn, an toàn khi lưu tham chiếu
    }
}

@Service
public class ProductQueryService {
    private final ProductRepository repository;

    public ProductQueryService(ProductRepository repository) {
        this.repository = repository;
    }

    @Cacheable(cacheNames = "products", key = "#id", sync = true)
    public ProductView getProduct(long id) {
        Product p = repository.findWithVariants(id)
                .orElseThrow(() -> new ProductNotFoundException(id));
        return new ProductView(
                p.getId(), p.getName(), p.getPriceVnd(),
                p.getVariants().stream().map(Variant::getSku).toList()
        );
    }
}
```

Ước lượng bộ nhớ trước khi chọn `maximumSize`: 10.000 bản ghi `ProductView` × ~2 KB ≈ 20 MB heap (số liệu minh hoạ; luôn đo lại bằng heap dump khi cache object lớn). Khi đầy, Caffeine dùng thuật toán W-TinyLFU để đẩy bớt các mục ít dùng nhất.

Khi mỗi loại dữ liệu cần một TTL khác nhau (tồn kho hiển thị chỉ được cũ tối đa 30 giây, cây danh mục cũ 1 giờ cũng ổn), dùng `registerCustomCache` (Spring 5.2.8+) để đăng ký tường minh từng vùng cache và tách tên `stockDisplay` khỏi `products`:

```java
@Bean
CacheManager cacheManager() {
    CaffeineCacheManager manager = new CaffeineCacheManager();
    manager.registerCustomCache("products", Caffeine.newBuilder()
            .maximumSize(10_000).expireAfterWrite(Duration.ofMinutes(10)).recordStats().build());
    manager.registerCustomCache("stockDisplay", Caffeine.newBuilder()
            .maximumSize(50_000).expireAfterWrite(Duration.ofSeconds(30)).recordStats().build());
    manager.registerCustomCache("categoryTree", Caffeine.newBuilder()
            .maximumSize(10).expireAfterWrite(Duration.ofHours(1)).recordStats().build());
    manager.setAllowNullValues(false); // ép method trả Optional hoặc ném lỗi thay vì cache null
    return manager;
}
```

Lưu ý: ngay khi bạn tự khai báo bean `CacheManager`, cấu hình `spring.cache.caffeine.spec` trong YAML sẽ lùi lại và toàn bộ cấu hình nằm trong code Java này.

Unit test thuần (`new ProductQueryService(...)`) không bao giờ đi qua proxy nên không bắt được lỗi quên `@EnableCaching`, self-invocation hay sai key. Luôn viết ít nhất một test tích hợp có Spring context:

```java
@SpringBootTest
class ProductCacheTest {
    @Autowired ProductQueryService query;
    @Autowired ProductAdminService admin;
    @Autowired CacheManager cacheManager;
    @MockitoBean ProductRepository repository; // Spring Boot 3.4+, thay cho @MockBean

    @BeforeEach
    void clearCaches() {
        cacheManager.getCacheNames().forEach(n -> cacheManager.getCache(n).clear());
    }

    @Test
    void secondReadHitsCacheAndUpdatePriceEvicts() {
        when(repository.findWithVariants(42L)).thenReturn(Optional.of(sampleProduct(42, 199_000)));
        when(repository.findById(42L)).thenReturn(Optional.of(sampleProduct(42, 199_000)));

        query.getProduct(42);
        query.getProduct(42);
        verify(repository, times(1)).findWithVariants(42L); // lần 2 hit cache

        admin.updatePrice(42, 249_000);
        query.getProduct(42);
        verify(repository, times(2)).findWithVariants(42L); // sau evict phải đọc lại DB
    }
}
```

Nhớ dọn sạch cache trong `@BeforeEach` vì Spring TestContext dùng lại cùng một `ApplicationContext` giữa các test method.

## 3. Xoá cache đúng lúc commit, nhiều instance và chống stampede

Cấu hình được Caffeine chạy mượt trên 1 máy mới đi được nửa đường. Khi chạy 6 pod trên production với giao dịch database đồng thời, ba bài toán khó nhất sẽ xuất hiện: khoảng hở giữa evict và commit, đồng bộ giữa các pod, và cache stampede lúc hết hạn.

### 3.1 Đồng bộ `@CacheEvict` với `@Transactional` và bài toán 6 pod

Khi một method vừa gắn `@Transactional` vừa gắn `@CacheEvict`, hai interceptor cùng bọc method đó. Nếu `@CacheEvict` chạy xong **trước** khi transaction kịp commit xuống database, một request đọc đến đúng mili giây kẽ hở đó sẽ bị miss cache, đọc phải giá cũ chưa commit từ DB, rồi ghi ngược giá cũ lại vào cache suốt 10 phút:

```flow
title: Bẫy race condition khi @CacheEvict chạy trước DB commit
actors: Admin request, Cache, Database, User request
Admin request -> Database: BEGIN; UPDATE price = 249.000 | Chưa commit.
Admin request -> Cache: evict("products", 42) | Advisor cache chạy trước commit!
User request -> Cache: get("products", 42) | Đến đúng khoảng hở trước commit.
Cache --> User request: miss
User request -> Database: SELECT price FROM products WHERE id = 42
Database --> User request: 199.000 (giá cũ) | Transaction của Admin chưa commit.
User request -> Cache: put(42, 199.000) | Giá cũ bị ghi ngược vào cache thêm 10 phút!
Admin request -> Database: COMMIT | DB đã là 249.000 nhưng cache giữ 199.000.
note: Sửa bằng TransactionAwareCacheManagerProxy hoặc @TransactionalEventListener(AFTER_COMMIT)
```

Cách bịt kín khoảng hở này trong Spring rất gọn: hoặc bọc `CacheManager` bằng `TransactionAwareCacheManagerProxy` (mọi thao tác `put`/`evict` nằm trong transaction đang mở được tự động hoãn tới **sau khi commit** thành công), hoặc bắn domain event rồi evict trong `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)`:

```java
@Bean
CacheManager cacheManager() {
    CaffeineCacheManager caffeine = new CaffeineCacheManager("products", "categories");
    caffeine.setCaffeine(Caffeine.newBuilder()
            .maximumSize(10_000).expireAfterWrite(Duration.ofMinutes(10)).recordStats());
    return new TransactionAwareCacheManagerProxy(caffeine); // hoãn evict tới sau commit
}

@Service
public class ProductAdminService {
    private final ProductRepository repository;

    public ProductAdminService(ProductRepository repository) {
        this.repository = repository;
    }

    @Transactional
    @CacheEvict(cacheNames = "products", key = "#id") // chỉ xoá nếu method xong không lỗi
    public void updatePrice(long id, long newPriceVnd) {
        Product p = repository.findById(id).orElseThrow();
        p.setPriceVnd(newPriceVnd);
    }

    @Transactional
    @Caching(evict = {
        @CacheEvict(cacheNames = "products", key = "#id"),
        @CacheEvict(cacheNames = "categories", allEntries = true)
    })
    public void moveToCategory(long id, long categoryId) {
        // ...
    }
}
```

Với `@CacheEvict`, tuỳ chọn `beforeInvocation = true` ép xoá cache ngay trước khi chạy method (kể cả khi method sau đó ném exception) — chỉ dùng khi bạn chấp nhận miss thêm 1 lần để tránh giữ dữ liệu nghi ngờ bẩn.

**Còn bài toán 6 pod chạy Caffeine?** Caffeine nằm trong từng JVM, nên `@CacheEvict` trên pod 1 không hề xoá bộ nhớ của 5 pod còn lại. Bạn có ba hướng giải quyết theo mức độ tăng dần:
1. **Chấp nhận độ cũ ngắn bằng TTL** (ví dụ đặt TTL 1 phút cho dữ liệu nhạy cảm như giá).
2. **Phát sự kiện invalidation** ("sản phẩm 42 đã đổi") qua Kafka hoặc Redis pub/sub để mọi pod nghe và tự gọi `cache.evict(42)`.
3. **Chuyển sang cache tập trung bằng Redis** để `@CacheEvict` có hiệu lực tức thì trên toàn cụm.

### 3.2 Chuyển sang Redis, chống cache stampede và đo hit ratio

Nhờ lớp abstraction, chuyển từ Caffeine sang Redis không phải sửa một dòng code nào trong `ProductQueryService` hay `ProductAdminService`:

```yaml
spring:
  cache:
    type: redis
    redis:
      time-to-live: 10m
      key-prefix: "shopnow:cache:v1:"
      cache-null-values: false
  data:
    redis:
      host: redis
      port: 6379
```

Mặc định Spring Data Redis dùng Java serialization (đòi `Serializable`, khó đọc khi debug). Hãy chuyển sang JSON và cấu hình thêm `CacheErrorHandler` để nếu Redis trục trặc, ứng dụng chỉ log cảnh báo và coi như cache miss (đọc DB chậm hơn chút) thay vì làm 500 toàn bộ API:

```java
@Configuration
@EnableCaching
class RedisCacheConfig implements CachingConfigurer {
    @Bean
    RedisCacheManagerBuilderCustomizer redisCacheCustomizer() {
        RedisCacheConfiguration json = RedisCacheConfiguration.defaultCacheConfig()
                .serializeValuesWith(SerializationPair.fromSerializer(
                        new GenericJackson2JsonRedisSerializer()));
        return builder -> builder
                .cacheDefaults(json.entryTtl(Duration.ofMinutes(10)))
                .withCacheConfiguration("stockDisplay", json.entryTtl(Duration.ofSeconds(30)));
    }

    @Override
    public CacheErrorHandler errorHandler() {
        return new SimpleCacheErrorHandler() {
            @Override
            public void handleCacheGetError(RuntimeException e, Cache cache, Object key) {
                log.warn("Redis cache get lỗi, fallback sang DB: key={}", key, e);
            }
        };
    }
}
```

Hai lưu ý thực chiến với Redis:
- **Khác biệt bản sao vs tham chiếu:** Redis lưu bản sao đã serialize nên mỗi lần đọc tạo object mới (không còn bẫy sửa tham chiếu), nhưng mỗi lần đọc tốn 1 chuyến đi về mạng (~0,5–1 ms).
- **Bẫy đổi tên class DTO:** `GenericJackson2JsonRedisSerializer` ghi kèm tên class đầy đủ vào JSON; nếu bạn refactor đổi package hoặc tên `ProductView`, dữ liệu cũ trong Redis sẽ lỗi deserialize. Cách an toàn là tăng phiên bản `key-prefix` (`v1:` → `v2:`) mỗi khi đổi cấu trúc DTO.

**Chống cache stampede với `sync = true`:** khi mục cache của sản phẩm hot hết hạn, 800 request trong cùng 1 giây cùng miss và dội 800 truy vấn đồng thời vào database. Bật `@Cacheable(cacheNames = "products", key = "#id", sync = true)` khiến Caffeine/provider khoá theo key: chỉ **1 thread** chạy method thật, các thread còn lại cùng key đứng chờ kết quả đó rồi dùng chung.

Ba giới hạn của `sync = true` cần nhớ rõ:
- Chỉ dùng được với **một** `cacheName` và **không** kết hợp được với `unless`.
- Khoá chỉ có tác dụng **trong nội bộ 1 JVM** (10 pod vẫn có tối đa 10 lời gọi xuống DB); muốn chống stampede liên pod cần TTL lệch ngẫu nhiên (jitter), làm mới nền (`refreshAfterWrite` dùng API Caffeine trực tiếp) hoặc khoá phân tán trên Redis.
- Nếu method thật bị treo 5 giây, mọi thread cùng key cũng bị chặn 5 giây.

**Đo hiệu quả thực tế qua Actuator:** khi bật `recordStats` (Caffeine) và khai báo trước `cache-names` (hoặc `registerCustomCache`, vì cache tạo động lúc runtime sẽ không tự đăng ký metric), Micrometer tự xuất `cache.gets{cache="products", result="hit|miss"}`, `cache.evictions` và `cache.size`:

| Quan sát trên Grafana | Chẩn đoán nhanh | Hành động |
|---|---|---|
| Hit ratio > 90%, tải DB giảm mạnh | Cache đang phát huy đúng tác dụng | Giữ nguyên |
| Hit ratio thấp, `size` kịch trần `maximumSize`, `evictions` cao | Tập dữ liệu nóng lớn hơn sức chứa cache | Tăng `maximumSize` (kiểm tra heap) |
| Hit ratio thấp nhưng `size` rất nhỏ | Key quá phân mảnh (chứa tham số thừa) hoặc TTL quá ngắn | Rà lại SpEL key, tăng TTL |
| Hit ratio gần 0% | Tham số thiếu `equals`/`hashCode`, hoặc gọi qua `this` | Sửa tham số thành `record`, kiểm tra proxy |

:::tip Đừng đoán cache đang chạy — luôn nhìn metric `cache.gets`
Nếu sau khi deploy thấy `cache.gets` đứng yên bằng 0 hoặc luôn toàn `miss`, 90% là rơi vào lỗi self-invocation, thiếu `@EnableCaching`, hoặc key không trùng do thiếu `equals`/`hashCode`.
:::

## 4. Bẫy thường gặp và over-engineering

Các lỗi dưới đây đều biên dịch xanh rờn và qua mặt unit test thông thường, nhưng gây sự cố ngay khi lên tải thật.

### 4.1 Để mặc định `ConcurrentMapCacheManager` không giới hạn, không TTL

- **Triệu chứng:** dữ liệu cũ hiển thị hàng giờ liền cho tới khi restart pod; heap JVM tăng đều theo thời gian rồi dính `OutOfMemoryError`.
- **Nguyên nhân:** chỉ thêm `spring-boot-starter-cache` mà không có Caffeine/Redis trên classpath (hoặc cấu hình Caffeine quên `maximumSize` và `expireAfterWrite`).
- **Cách phát hiện:** kiểm tra loại `CacheManager` qua `/actuator/caches` hoặc log khởi động; heap dump thấy `ConcurrentHashMap` phình to bên trong `ConcurrentMapCache`.
- **Cách sửa:** thêm Caffeine hoặc Redis, chốt cứng `spring.cache.type`, luôn khai báo đủ `maximumSize` và `expireAfterWrite` / `time-to-live`.

### 4.2 Hai method dùng chung tên cache gây `ClassCastException`

- **Triệu chứng:** `ClassCastException` xuất hiện ngay sau khi thêm một method `@Cacheable` mới, hoặc tệ hơn là trả nhầm dữ liệu cùng kiểu (ví dụ trả giá sản phẩm A cho màn hình khác).
- **Nguyên nhân:** `SimpleKeyGenerator` chỉ dùng giá trị tham số làm key và không gắn tên method; hai method dùng chung `"products"` và cùng tham số `42` ghi đè đúng cùng một entry.
- **Cách phát hiện:** tìm toàn bộ `@Cacheable(` trong repo và kiểm tra xem có tên cache nào bị chia sẻ giữa hai method trả về kiểu hoặc ngữ nghĩa khác nhau không.
- **Cách sửa:** mỗi loại dữ liệu một `cacheNames` riêng (`products`, `stockDisplay`); nếu buộc dùng chung, thêm tiền tố phân biệt vào `key = "'stock:' + #id"`.

### 4.3 Sửa object lấy từ Caffeine làm nhiễm bẩn cache

- **Triệu chứng:** một sản phẩm bỗng hiển thị sai giá/trạng thái cho toàn bộ người dùng sau một request cụ thể; lỗi biến mất nếu chuyển tạm sang Redis.
- **Nguyên nhân:** Caffeine lưu tham chiếu tới object trong heap; bất kỳ caller nào gọi setter hoặc sửa `List` bên trong kết quả đều đang sửa thẳng bản trong cache.
- **Cách phát hiện:** rà các method `@Cacheable` đang trả về entity JPA hoặc POJO có setter/collection mutable.
- **Cách sửa:** chỉ cache Java `record` bất biến có `List.copyOf(...)`; tuyệt đối không cache entity JPA đang được Hibernate quản lý (vừa mutable vừa dính lazy proxy/session đã đóng).

### 4.4 `@Cacheable` bị bỏ qua im lặng (self-invocation, `private`/`final`, thiếu `equals`)

- **Triệu chứng:** gọi API hai lần liên tiếp nhưng log SQL vẫn in ra hai lần, hoặc `cache.gets` bằng 0 dù code đã gắn `@Cacheable`.
- **Nguyên nhân:** thiếu `@EnableCaching`; gọi method `@Cacheable` qua `this` từ method khác trong cùng class (bỏ qua proxy); đặt annotation lên method `private`/`final`; tạo object bằng `new` thay vì lấy bean Spring; hoặc tham số object phức tạp không override `equals`/`hashCode`.
- **Cách phát hiện:** viết `@SpringBootTest` mock repository và dùng `verify(..., times(1))` như Mục 2.2; kiểm tra metric `cache.gets`.
- **Cách sửa:** tách method cần cache sang bean khác (như `ProductQueryService`), đảm bảo method là `public` không `final`, dùng `record` cho tham số truy vấn.

:::pitfall Không bao giờ cache dữ liệu dùng cho quyết định ghi
Đọc tồn kho, số dư ví hay hạn mức tín dụng từ cache để quyết định có cho đặt hàng/trừ tiền hay không là mở cửa cho lỗi bán vượt (overselling) và âm số dư. Cache chỉ dùng để hiển thị (`stockDisplay` trên trang chi tiết); mọi quyết định ghi bắt buộc kiểm tra trên nguồn dữ liệu gốc trong transaction database.
:::

## 5. Trade-off và khi nào không dùng

Thêm cache tức là chấp nhận đánh đổi **tính tươi mới (consistency)** để lấy **độ trễ thấp và giảm tải DB**. Bảng dưới giúp bạn chọn đúng provider và chiến lược làm mới:

| Tiêu chí | Caffeine (trong JVM) | Redis (qua mạng) |
|---|---|---|
| Độ trễ đọc | Vài trăm nano giây | Khoảng 0,5–1 ms (1 vòng mạng) |
| Đồng bộ giữa nhiều pod | Không — mỗi pod 1 bản riêng | Có — 1 nguồn cache chung |
| Sống qua lần restart pod | Không | Có |
| Dữ liệu lưu trữ | Tham chiếu (bắt buộc bất biến) | Bản sao serialize (JSON/binary) |
| Chi phí vận hành | Bằng 0 | Cần vận hành cụm Redis, xử lý fallback |
| Nên chọn khi | Đọc cực nhiều, chịu được cũ vài phút | Nhiều pod cần thấy ngay khi sửa, tập dữ liệu lớn |

*(Mô hình 2 tầng Caffeine + Redis chỉ nên dùng khi đã đo thấy Redis một tầng không chịu nổi độ trễ hoặc băng thông, vì bạn phải giải thêm bài toán invalidation đồng thời cho cả hai tầng.)*

| Chiến lược giữ dữ liệu mới | Độ cũ tối đa | Độ phức tạp |
|---|---|---|
| Chỉ dùng TTL | Bằng TTL | Thấp nhất |
| TTL + `@CacheEvict` trên đường ghi | Gần 0 (Redis); bằng TTL ở pod khác (Caffeine) | Thấp |
| TTL + sự kiện invalidation (Kafka/PubSub) | Gần 0 trên mọi pod | Trung bình |
| `@CachePut` ghi đè trực tiếp | Gần 0 | Dễ lệch nếu hàm ghi không trả đúng DTO của hàm đọc |

**Khi nào KHÔNG nên thêm cache:**
- Dữ liệu dùng để ra quyết định ghi (tồn kho khi trừ kho, số dư ví, trạng thái thanh toán).
- Truy vấn đã đủ nhanh (vài ms) hoặc tần suất gọi thấp: thêm cache chỉ thêm chỗ có thể lệch dữ liệu mà không đổi được gì đáng kể. Hãy đo trước rồi mới cache.
- Dữ liệu riêng theo từng người dùng và hiếm khi lặp lại (tỉ lệ hit rất thấp, chỉ tốn RAM vô ích).

Cây quyết định nhanh trước khi gắn `@Cacheable`:

```text
Method này dùng cho quyết định ghi (tồn kho, số dư)?  -> KHÔNG cache
Truy vấn đã nhanh hoặc ít người gọi?                  -> KHÔNG cache
Đọc nhiều, đổi ít, chấp nhận độ cũ nhất định:
  ├─ 1 pod hoặc chịu được cũ theo TTL ngắn           -> Caffeine
  └─ Nhiều pod cần thấy thay đổi ngay                -> Redis
     (hoặc Caffeine + Kafka/Redis pub-sub invalidation)
Luôn kèm: cacheName riêng, key rõ, record bất biến, TTL + maxSize,
          @CacheEvict sau commit, sync=true cho key nóng, metric hit
```

## 6. Checklist khi Review PR

Dùng nhanh 6 điểm sau mỗi khi review PR có đụng tới `@Cacheable` hoặc `@CacheEvict`:

- **Đã chốt `spring.cache.type` cùng `maximumSize` và TTL chưa?** Tuyệt đối không để rơi về `ConcurrentMapCacheManager` mặc định.
- **Tên cache và key có tách biệt hoàn toàn không?** Không dùng chung một `cacheName` cho hai method khác kiểu trả về; key tường minh và tham số phức tạp phải có `equals`/`hashCode` (ưu tiên `record`).
- **Giá trị trả về có bất biến không?** Cấm cache entity JPA hoặc POJO mutable khi dùng Caffeine; kiểm tra `List.copyOf` với collection.
- **Có lỗi self-invocation hay evict trước commit không?** Method `@Cacheable` phải được gọi từ bean khác; nếu `@CacheEvict` đi cùng `@Transactional`, cần `TransactionAwareCacheManagerProxy` hoặc `@TransactionalEventListener(AFTER_COMMIT)`.
- **Đường ghi có đủ `@CacheEvict` và tính tới trường hợp nhiều pod chưa?** Nếu chạy Caffeine trên nhiều pod, xác nhận nghiệp vụ chấp nhận độ cũ bằng TTL hay cần chuyển Redis/event.
- **Đã có integration test kiểm tra hit/evict qua proxy và metric `recordStats` chưa?** Với Redis, kiểm tra xem đã có `CacheErrorHandler` và JSON serializer thay cho Java serialization chưa.

## 7. Góc phỏng vấn

Phỏng vấn về Spring Cache không dừng ở thuộc tên 4 annotation; interviewer muốn kiểm tra bạn có hiểu cơ chế proxy, biết điểm chết về nhất quán dữ liệu và xử lý được bài toán nhiều instance hay không.

:::interview "`@Cacheable` hoạt động thế nào? Key được sinh ra sao và vì sao có lúc cache không có tác dụng?"
`@EnableCaching` đăng ký `CacheInterceptor` bọc bean bằng proxy. Khi gọi method từ bên ngoài, proxy đánh giá `condition`, sinh key (mặc định qua `SimpleKeyGenerator`), rồi tra `CacheManager`: hit thì trả luôn, miss thì chạy method thật, kiểm tra `unless` và lưu kết quả.

Key mặc định **không chứa tên method** (0 tham số → `SimpleKey.EMPTY`, 1 tham số → chính nó, nhiều tham số → `SimpleKey`), nên hai method chung tên cache và cùng tham số sẽ đè nhau gây `ClassCastException`.

Cache bị bỏ qua khi: thiếu `@EnableCaching`, gọi qua `this` (self-invocation), method `private`/`final`, object tạo bằng `new`, hoặc tham số thiếu `equals`/`hashCode`. Ngoài ra, thiếu thư viện cache trên classpath khiến Boot dùng `ConcurrentMapCacheManager` không TTL, không giới hạn kích thước.

**Follow-up hay gặp:**
- *"`sync = true` giải quyết vấn đề gì và có giới hạn nào?"* → Chống cache stampede bằng cách khoá theo key để chỉ 1 thread tính toán khi miss, các thread khác chờ kết quả. Giới hạn: chỉ dùng được với 1 `cacheName`, không đi kèm `unless`, và khoá chỉ có hiệu lực **trong cùng 1 JVM** (không chặn stampede giữa nhiều pod).
- *"Vì sao không nên cache entity JPA?"* → Hai lý do: entity JPA là mutable (với Caffeine, caller sửa field là sửa luôn bản trong cache) và gắn với persistence context (quan hệ lazy sẽ ném `LazyInitializationException` khi đọc ra ngoài transaction). Luôn ánh xạ sang `record` bất biến.

**Bị trừ điểm:** nói "Spring tự biết khi nào DB đổi để tự xoá cache", hoặc bỏ qua việc đặt TTL và `maximumSize`.
:::

:::interview "Chọn Caffeine hay Redis cho Spring Cache? Chạy 6 instance thì giữ dữ liệu nhất quán và chống stampede thế nào?"
- **Caffeine** nằm trong JVM: đọc tính bằng nano giây, không tốn hạ tầng, nhưng mỗi pod giữ 1 bản riêng, lưu tham chiếu (phải bất biến) và mất sạch khi restart. **Redis** dùng chung giữa mọi pod, lưu bản sao đã serialize (JSON), sống qua restart nhưng mỗi lần đọc tốn 1 chuyến đi về mạng (~0,5–1 ms) và cần `CacheErrorHandler` để fallback khi Redis lỗi.
- **Nhất quán trên 6 pod với Caffeine:** `@CacheEvict` chỉ xoá ở đúng pod nhận request ghi. Ba phương án: chấp nhận độ cũ bằng TTL ngắn; bắn sự kiện invalidation qua Kafka/Redis pub/sub để 6 pod cùng evict; hoặc chuyển sang Redis để `@CacheEvict` tác dụng toàn cụm.
- **Bịt khoảng hở evict trước commit:** bọc `CacheManager` bằng `TransactionAwareCacheManagerProxy` hoặc xoá cache trong `@TransactionalEventListener(phase = AFTER_COMMIT)`.
- **Stampede liên pod:** `sync = true` chỉ khoá nội bộ JVM; tải lớn cần kết hợp jitter cho TTL, `refreshAfterWrite` (Caffeine) hoặc khoá phân tán trên Redis.

**Follow-up hay gặp:**
- *"Mô hình 2 tầng Caffeine trước Redis có lợi gì và khó ở đâu?"* → Lợi: vừa đạt tốc độ nano giây cho hot key, vừa có tầng dùng chung chống tải DB khi restart pod. Khó: phải đồng bộ invalidation tới cả Redis lẫn Caffeine của mọi pod (thường qua Redis pub/sub hoặc Kafka), tăng mạnh độ phức tạp vận hành nên chỉ làm khi đã đo 1 tầng không đủ.
- *"Metric cho thấy hit ratio thấp trong khi `cache.size` rất nhỏ — bạn nghi ngờ gì?"* → Thường không phải do cache đầy, mà do key quá phân mảnh (chứa tham số không cần thiết như timestamp/requestId), TTL quá ngắn, tham số không override `equals`/`hashCode`, hoặc lời gọi không đi qua proxy (self-invocation).

**Bị trừ điểm:** chọn Redis với lý do "nhanh hơn cache trong RAM", hoặc quên bài toán 5 pod còn lại vẫn giữ giá cũ khi dùng Caffeine.
:::

## Key takeaways

- `@Cacheable` chạy qua AOP proxy: gọi qua `this`, method `private`/`final` hay object tự `new` sẽ bỏ qua cache hoàn toàn.
- Key mặc định không gồm tên method; tách `cacheNames` theo từng loại dữ liệu và khai báo `key` tường minh để tránh `ClassCastException`.
- Đừng để Boot rơi về `ConcurrentMapCacheManager`; chốt `spring.cache.type` (Caffeine/Redis) kèm `maximumSize`, TTL và `recordStats`.
- Caffeine lưu tham chiếu nên chỉ cache Java `record` bất biến, tuyệt đối không cache entity JPA hay dùng cache cho quyết định ghi (tồn kho, số dư).
- Hoãn `@CacheEvict` tới sau commit bằng `TransactionAwareCacheManagerProxy` hoặc `AFTER_COMMIT`; trên nhiều pod chọn TTL ngắn, event invalidation hoặc Redis.
- Dùng `sync = true` để chống stampede trong 1 JVM, thêm `CacheErrorHandler` khi dùng Redis và luôn kiểm chứng cache bằng integration test đi qua proxy thật.
