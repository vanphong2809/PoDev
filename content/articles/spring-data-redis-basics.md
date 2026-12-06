---
id: art-spring-data-redis-basics
slug: spring-data-redis-basics
title: "Spring Data Redis: RedisTemplate, serializer, @Cacheable và timeout"
summary: "Kết nối Spring Boot với Redis qua Lettuce, chọn RedisTemplate hay StringRedisTemplate, cấu hình serializer JSON, @Cacheable với TTL riêng cho từng cache, timeout, test bằng Testcontainers và các sự cố hay gặp."
topic: redis
subtopic: "Nền tảng"
level: basic
readTimeMin: 20
tags: [redis, spring-data-redis, lettuce, jedis, cacheable, serializer, testcontainers]
updatedAt: 2026-11-13
relatedQuestions: [q-redis-11, q-redis-12, q-redis-13]
relatedArticles: [redis-data-structures, redis-caching-patterns, redis-production-operations, spring-boot-production, redis-fundamentals, redis-java-clients]
---

Thêm `spring-boot-starter-data-redis` vào project là có Redis chạy được trong năm phút. Nhưng cấu hình mặc định có ba cái bẫy: value được lưu bằng Java serialization khó đọc và dễ vỡ khi đổi class, cache không có thời hạn, và lệnh chờ Redis tới 60 giây khi Redis chậm. Bài này đi qua cách Spring nói chuyện với Redis, cấu hình lại ba điểm đó, và các sự cố bạn sẽ gặp nếu bỏ qua.

## 1. Tổng quan: Spring Data Redis là gì và tại sao cần

Mục này đặt Spring Data Redis vào bức tranh: ứng dụng ShopNow cần gì từ nó và nó đứng ở đâu giữa code và Redis.

### 1.1 Vấn đề cần giải quyết

Service catalog của ShopNow viết bằng Spring Boot 3. Đội muốn cache kết quả `getProduct(id)` vào Redis để giảm tải PostgreSQL, và lưu giỏ hàng bằng Hash (bài 1.2). Viết tay bằng thư viện client thuần nghĩa là tự quản lý kết nối, tự chuyển object Java thành byte và ngược lại, tự viết lại logic "có trong cache thì trả, không thì gọi database rồi ghi vào cache" ở hàng chục method.

Một lập trình viên làm theo hướng dẫn mạng, thêm `@Cacheable` và chạy ngay. Hai tuần sau, khi Redis bị nghẽn mạng 30 giây, toàn bộ thread Tomcat của service catalog bị treo chờ Redis, service ngừng trả lời dù database vẫn khoẻ. Cùng tuần, một bản deploy đổi tên field trong `ProductView` làm mọi request đọc cache lỗi `SerializationException`.

### 1.2 Spring Data Redis là gì

**Spring Data Redis** là module của Spring cung cấp lớp trừu tượng để làm việc với Redis: quản lý kết nối qua một driver (**Lettuce** mặc định, hoặc **Jedis**), lớp tiện ích **`RedisTemplate`** để gọi lệnh với chuyển đổi kiểu tự động, và cài đặt **`RedisCacheManager`** để annotation cache của Spring (`@Cacheable`, `@CacheEvict`) lưu vào Redis.

Hình dung nó như **phiên dịch viên kiêm lễ tân**: code Java nói chuyện bằng object, Redis chỉ hiểu byte; Spring Data Redis dịch hai chiều (serializer), giữ đường dây liên lạc luôn mở (connection factory), và với `@Cacheable`, đứng chặn trước cửa method để trả lời luôn nếu đã có câu trả lời.

```text
  @Service ProductService
      |  @Cacheable("products")      CartService
      v                                   |
  CacheInterceptor (proxy)                v
      |                            StringRedisTemplate
      v                                   |
  RedisCacheManager / RedisCache          |
      \___________________  ______________/
                          \/
               RedisConnectionFactory (Lettuce)
                          |
                       Redis 7.x
```

### 1.3 Dùng để làm gì

- Cache kết quả method bằng annotation, không viết code đọc ghi cache thủ công.
- Gọi trực tiếp các cấu trúc dữ liệu (Hash, Sorted set, HyperLogLog) qua `opsForHash()`, `opsForZSet()`...
- Pipeline, transaction, script Lua (bài 2.1, 2.3), Pub/Sub và Stream (bài 2.5).
- Kết hợp với Spring Session để lưu session dùng chung (bài 3.4).

### 1.4 Vì sao chọn Spring Data Redis (và khi nào không)

| Cách | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Spring Data Redis (Lettuce) | Tích hợp Spring Boot, cache annotation, cấu hình qua properties | Thêm một lớp trừu tượng, mặc định cần chỉnh lại | Đa số ứng dụng Spring |
| Lettuce hoặc Jedis thuần | Kiểm soát đầy đủ, ít lớp | Tự quản lý kết nối, chuyển đổi kiểu | Thư viện, ứng dụng không dùng Spring |
| Redisson | Có sẵn khoá phân tán, cấu trúc phân tán, cache cục bộ đồng bộ | API riêng, thư viện lớn | Cần khoá, semaphore, cache hai tầng có sẵn |

Khi nào **không** dùng `@Cacheable` với Redis: dữ liệu cần cập nhật nguyên tử từng phần (dùng `RedisTemplate` với Hash), hoặc dữ liệu rất nóng mà mỗi round trip mạng đều đáng kể (thêm cache trong JVM, bài 2.2).

### 1.5 Bài viết này đi qua những gì

- Thuật ngữ: connection factory, template, serializer, cache manager.
- Cơ chế: Lettuce dùng chung kết nối thế nào; serializer biến object thành byte ra sao; một lời gọi `@Cacheable` đi qua những bước nào.
- Thực hành: cấu hình `application.yml`, serializer JSON, TTL theo từng cache, xử lý khi Redis lỗi, test với Testcontainers.
- Năm sự cố hay gặp nhất khi dùng cấu hình mặc định.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Lettuce | Driver Redis dựa trên Netty, bất đồng bộ, một kết nối dùng chung được cho nhiều thread | Mặc định của Spring Boot từ 2.0 |
| Jedis | Driver đồng bộ, mỗi kết nối chỉ một thread dùng tại một thời điểm, cần pool | `JedisPool` |
| `RedisConnectionFactory` | Bean tạo và quản lý kết nối tới Redis | `LettuceConnectionFactory` |
| `RedisTemplate<K, V>` | Lớp gọi lệnh Redis, chuyển key và value qua serializer | `redisTemplate.opsForValue()` |
| `StringRedisTemplate` | `RedisTemplate` mà key và value đều là `String` | Đọc được bằng `redis-cli` |
| Serializer | Chuyển object Java thành byte và ngược lại | `StringRedisSerializer`, `Jackson2JsonRedisSerializer` |
| `RedisCacheManager` | Cài đặt Spring Cache dùng Redis | Tạo `RedisCache` cho mỗi tên cache |
| Command timeout | Thời gian tối đa chờ kết quả một lệnh | `spring.data.redis.timeout=500ms` |

Mô hình tư duy: **ba tầng**. Tầng kết nối (factory, Lettuce) lo đường truyền; tầng chuyển đổi (serializer) lo định dạng byte; tầng tiện ích (template, cache manager) lo cách bạn viết code. Mỗi sự cố trong bài thuộc về một tầng cụ thể.

## 3. Cơ chế hoạt động

Mục này đi qua ba cơ chế: kết nối Lettuce, serializer, và lời gọi `@Cacheable`.

### 3.1 Lettuce: nhiều thread, một kết nối

Spring Boot tự cấu hình `LettuceConnectionFactory` từ các thuộc tính `spring.data.redis.*`. Mặc định, Lettuce dùng **một kết nối TCP chung** cho mọi lệnh thông thường của ứng dụng:

1. Thread A gọi `GET`, thread B gọi `HINCRBY` gần như cùng lúc.
2. Lettuce ghi cả hai lệnh vào cùng socket qua Netty, đưa mỗi lệnh vào **hàng đợi lệnh đang chờ** của kết nối.
3. Redis trả kết quả theo đúng thứ tự nhận; Lettuce khớp từng kết quả với lệnh đầu hàng đợi và đánh thức thread tương ứng.
4. Thread chờ kết quả tối đa bằng **command timeout**. Nếu không cấu hình `spring.data.redis.timeout`, Lettuce dùng mặc định **60 giây**.

Cách này hiệu quả (không cần pool cho lệnh thường), nhưng có hệ quả khi Redis chậm. Sơ đồ dưới cho thấy một lệnh chậm làm các lệnh phía sau trên cùng kết nối cũng chậm theo:

```flow
title: Redis chậm, mọi thread dùng chung kết nối cùng chờ
actors: Thread Tomcat A, Thread Tomcat B, Lettuce (1 kết nối), Redis
Thread Tomcat A -> Lettuce (1 kết nối): GET products::1001 | Lệnh vào hàng đợi của kết nối.
Lettuce (1 kết nối) -> Redis: gửi GET
Thread Tomcat B -> Lettuce (1 kết nối): GET products::2002 | Xếp sau lệnh của A trên cùng socket.
Lettuce (1 kết nối) -> Redis: gửi GET
note Redis: Redis đang bận một lệnh chậm hoặc mạng nghẽn, chưa trả lời
Thread Tomcat A -x Lettuce (1 kết nối): chờ tới command timeout | Không cấu hình thì 60 giây.
Thread Tomcat B -x Lettuce (1 kết nối): cũng chờ tới timeout | 200 thread Tomcat có thể cùng treo như vậy.
note: Timeout ngắn (vài trăm ms) cộng xử lý lỗi cache giúp ứng dụng trả lời từ database thay vì treo
```

Pool kết nối (`spring.data.redis.lettuce.pool.*`, cần thư viện `commons-pool2`) chỉ cần thiết khi dùng lệnh chặn (`BLPOP`) hoặc transaction `MULTI`, vốn phải độc chiếm một kết nối. Jedis thì ngược lại: mỗi thread lấy một kết nối từ pool, nên pool là bắt buộc và kích thước pool là giới hạn số lệnh đồng thời.

**Hệ quả thực tế:** luôn đặt `spring.data.redis.timeout` (ShopNow dùng 500 ms cho cache) và `connect-timeout`. Với Lettuce, đừng thêm pool "cho chắc" nếu không dùng lệnh chặn hay transaction.

### 3.2 Serializer: object thành byte

Redis chỉ lưu byte. Mỗi `RedisTemplate` có bốn serializer: cho key, value, hash key, hash value.

- **`RedisTemplate<Object, Object>`** mà Spring Boot tạo sẵn dùng `JdkSerializationRedisSerializer` cho cả key và value. Key `"product:1001"` trở thành chuỗi byte bắt đầu bằng `\xac\xed\x00\x05t\x00\x0c` (header của Java serialization). Trong `redis-cli`, bạn không tìm được key bằng tên quen thuộc, và value chỉ đọc được bằng Java với đúng class đó.
- **`StringRedisTemplate`** dùng `StringRedisSerializer` (UTF-8) cho tất cả: key và value đọc được bằng `redis-cli`, dùng chung được với service viết bằng ngôn ngữ khác.
- **`Jackson2JsonRedisSerializer<T>`** chuyển object thành JSON theo một kiểu cụ thể; **`GenericJackson2JsonRedisSerializer`** ghi thêm thuộc tính `@class` chứa tên class vào JSON để đọc lại đúng kiểu với mọi loại object.

Điểm cần cẩn thận: dữ liệu trong Redis **sống lâu hơn một bản deploy**. Java serialization gắn với `serialVersionUID` và cấu trúc class; `GenericJackson2JsonRedisSerializer` gắn với tên class đầy đủ. Đổi tên class, chuyển package hay đổi cấu trúc mà dữ liệu cũ còn trong Redis là lỗi khi đọc.

**Hệ quả thực tế:** key luôn là chuỗi (`StringRedisSerializer`); value là JSON theo kiểu cụ thể; khi đổi cấu trúc không tương thích, đổi tiền tố key (ví dụ `products-v2`) để dữ liệu cũ không bao giờ bị đọc.

### 3.3 Một lời gọi `@Cacheable` đi qua những bước nào

`@EnableCaching` làm Spring bọc bean có annotation cache bằng **proxy**. Khi controller gọi `productService.getProduct(1001)`:

1. Proxy (`CacheInterceptor`) tính **key cache** từ tham số: mặc định là chính tham số `1001`, hoặc biểu thức SpEL trong `key = "..."`.
2. `RedisCache` ghép tên cache và key thành key Redis: mặc định `products::1001`.
3. Gửi `GET products::1001`. Có dữ liệu thì giải mã bằng serializer và trả về, **không gọi method thật**.
4. Không có thì gọi method thật (truy vấn database), rồi `SET products::1001 <value>` kèm TTL nếu cấu hình có TTL.

Sơ đồ dưới cho thấy một lần miss rồi một lần hit:

```flow
title: @Cacheable: lần đầu miss gọi database, lần sau hit trả từ Redis
actors: Controller, Proxy @Cacheable, Redis, ProductService + DB
Controller -> Proxy @Cacheable: getProduct(1001) | Gọi qua proxy, không gọi thẳng object.
Proxy @Cacheable -> Redis: GET products::1001 | Key = tên cache + "::" + key.
Redis --> Proxy @Cacheable: (nil) | Miss.
Proxy @Cacheable -> ProductService + DB: gọi method thật | Truy vấn PostgreSQL 40 ms.
ProductService + DB --> Proxy @Cacheable: ProductView
Proxy @Cacheable -> Redis: SET products::1001 {json} PX 600000 | TTL 10 phút nếu đã cấu hình.
Proxy @Cacheable --> Controller: ProductView
Controller -> Proxy @Cacheable: getProduct(1001) lần sau | Request khác, vài giây sau.
Proxy @Cacheable -> Redis: GET products::1001
Redis --> Proxy @Cacheable: {json} | Hit: method thật không chạy.
```

Ba giá trị mặc định của `RedisCacheConfiguration.defaultCacheConfig()` đáng chú ý: value dùng **Java serialization**, **không có TTL** (cache tồn tại mãi), và **cho phép cache giá trị `null`**. Thuộc tính Spring Boot tương ứng: `spring.cache.redis.time-to-live`, `spring.cache.redis.cache-null-values` (mặc định `true`), `spring.cache.redis.key-prefix`.

Hai giới hạn của proxy: gọi method `@Cacheable` **từ chính class đó** (`this.getProduct()`) không đi qua proxy nên không có cache; và `@Cacheable(sync = true)` chỉ đồng bộ các thread **trong cùng một JVM**, 20 instance vẫn có thể cùng gọi database khi key hết hạn (bài 2.2 xử lý stampede).

**Hệ quả thực tế:** luôn cấu hình serializer và TTL cho cache manager; quyết định có cache `null` hay không theo bài toán (có ích để chống truy vấn id không tồn tại, nhưng phải có TTL ngắn).

## 4. Sử dụng trong thực tế

Mục này cấu hình service catalog ShopNow từ đầu, sửa cả ba điểm mặc định nguy hiểm.

### 4.1 Phụ thuộc và `application.yml`

Thêm starter (Lettuce đi kèm) và starter cache:

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-data-redis</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-cache</artifactId>
</dependency>
```

Cấu hình kết nối với timeout rõ ràng. Từ Spring Boot 3.0, tiền tố là `spring.data.redis` (Boot 2.x là `spring.redis`):

```yaml
spring:
  data:
    redis:
      host: ${REDIS_HOST:localhost}
      port: 6379
      username: catalog-app           # user ACL (Redis 6+)
      password: ${REDIS_PASSWORD}
      timeout: 500ms                  # command timeout, thay mặc định 60 giây
      connect-timeout: 1s
  cache:
    type: redis
```

Vì sao 500 ms: một lệnh `GET` bình thường mất dưới 1 ms; nếu sau 500 ms chưa có kết quả, Redis đang có vấn đề và ứng dụng nên đi đường lui (đọc database) thay vì giữ thread. Với lệnh chạy lâu có chủ đích (script, `SCAN` lớn) dùng một connection factory riêng với timeout dài hơn.

### 4.2 `RedisTemplate` với serializer JSON

Đoạn cấu hình dưới tạo template cho `ProductView` (một record Java). Để ý key dùng `StringRedisSerializer`, value dùng `Jackson2JsonRedisSerializer` gắn với đúng kiểu.

```java
@Configuration
public class RedisConfig {

    @Bean
    RedisTemplate<String, ProductView> productTemplate(RedisConnectionFactory factory,
                                                        ObjectMapper objectMapper) {
        var template = new RedisTemplate<String, ProductView>();
        template.setConnectionFactory(factory);
        template.setKeySerializer(RedisSerializer.string());
        template.setValueSerializer(new Jackson2JsonRedisSerializer<>(objectMapper, ProductView.class));
        template.setHashKeySerializer(RedisSerializer.string());
        template.setHashValueSerializer(RedisSerializer.string());
        return template;
    }
}

public record ProductView(long id, String name, long priceVnd, int stock) {}
```

Kết quả trong `redis-cli`: `GET catalog:product:1001` trả `{"id":1001,"name":"Ao thun","priceVnd":199000,"stock":12}`, đọc được bằng mắt, đọc được từ service Node.js nếu cần. Dùng `ObjectMapper` của Spring Boot để giữ cấu hình chung (module Java time, cách đặt tên). Với dữ liệu chỉ là chuỗi và số, `StringRedisTemplate` là đủ và đơn giản nhất.

### 4.3 Cache manager: TTL và serializer cho từng cache

Spring Boot cho phép tuỳ biến cache manager qua `RedisCacheManagerBuilderCustomizer`. Đoạn dưới đặt cấu hình mặc định an toàn và TTL riêng cho hai cache:

```java
@Configuration
@EnableCaching
public class CacheConfig {

    @Bean
    RedisCacheConfiguration defaultCacheConfig() {
        return RedisCacheConfiguration.defaultCacheConfig()
            .entryTtl(Duration.ofMinutes(10))                 // không còn cache vĩnh viễn
            .disableCachingNullValues()
            .computePrefixWith(name -> "catalog:v1:" + name + "::")
            .serializeValuesWith(SerializationPair.fromSerializer(RedisSerializer.json()));
    }

    @Bean
    RedisCacheManagerBuilderCustomizer perCacheTtl(ObjectMapper objectMapper) {
        var productJson = new Jackson2JsonRedisSerializer<>(objectMapper, ProductView.class);
        return builder -> builder
            .withCacheConfiguration("products", defaultCacheConfig()
                .entryTtl(Duration.ofMinutes(10))
                .serializeValuesWith(SerializationPair.fromSerializer(productJson)))
            .withCacheConfiguration("categories", defaultCacheConfig()
                .entryTtl(Duration.ofHours(1)));
    }
}
```

Các quyết định: `computePrefixWith` thêm tiền tố service và phiên bản `v1` (đổi cấu trúc thì nâng thành `v2`, sự cố 5.2); `RedisSerializer.json()` là `GenericJackson2JsonRedisSerializer` dùng cho cache chưa khai báo riêng; cache `products` dùng serializer theo kiểu cụ thể để JSON không chứa `@class`; danh mục ít đổi nên TTL 1 giờ.

### 4.4 Dùng annotation trong service

```java
@Service
public class ProductService {
    private final ProductRepository repository;

    public ProductService(ProductRepository repository) { this.repository = repository; }

    @Cacheable(cacheNames = "products", key = "#id")
    public ProductView getProduct(long id) {
        return repository.findView(id).orElseThrow(() -> new ProductNotFoundException(id));
    }

    @CacheEvict(cacheNames = "products", key = "#command.productId()")
    @Transactional
    public void changePrice(ChangePriceCommand command) {
        repository.updatePrice(command.productId(), command.newPriceVnd());
    }
}
```

Hai lưu ý: ném exception khi không tìm thấy thì không có gì được cache (khác với trả `null`); `@CacheEvict` mặc định xoá **sau** khi method chạy xong nhưng có thể **trước khi transaction commit** tuỳ thứ tự proxy, tạo khe hở để request khác ghi lại giá cũ. Bài 2.2 xử lý bằng xoá sau commit (`transactionAware()` của `RedisCacheManager` hoặc listener sau commit).

### 4.5 Redis lỗi thì cache không được làm sập service

Mặc định, lỗi kết nối Redis trong `@Cacheable` được ném lên như exception của method, nên Redis chết là API sản phẩm chết theo. Cấu hình `CacheErrorHandler` để ghi log và đi tiếp tới database:

```java
@Configuration
public class CacheErrorConfig implements CachingConfigurer {
    @Override
    public CacheErrorHandler errorHandler() {
        return new LoggingCacheErrorHandler();   // ghi log lỗi get/put/evict, không ném
    }
}
```

Với `LoggingCacheErrorHandler`, lỗi `GET` được coi như miss, method thật chạy. Kết hợp timeout 500 ms ở mục 4.1, Redis chậm chỉ làm request chậm thêm tối đa 0,5 giây thay vì treo. Cần đi kèm: theo dõi tải database khi Redis lỗi (toàn bộ request sẽ đổ về database) và bộ ngắt mạch nếu database không chịu nổi.

### 4.6 Test với Testcontainers

Test tích hợp chạy Redis thật trong Docker. Từ Spring Boot 3.1, `@ServiceConnection` tự đặt `host` và `port`; với `GenericContainer` cần khai báo `name = "redis"`:

```java
@SpringBootTest
@Testcontainers
class ProductCacheIT {
    @Container
    @ServiceConnection(name = "redis")
    static GenericContainer<?> redis =
        new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine")).withExposedPorts(6379);

    @Autowired ProductService productService;
    @Autowired StringRedisTemplate redisTemplate;
    @MockitoSpyBean ProductRepository repository;   // Boot 3.4+, bản cũ dùng @SpyBean

    @Test
    void second_call_hits_cache_and_key_has_ttl() {
        productService.getProduct(1001L);
        productService.getProduct(1001L);

        verify(repository, times(1)).findView(1001L);
        assertThat(redisTemplate.getExpire("catalog:v1:products::1001")).isBetween(1L, 600L);
    }
}
```

Test kiểm tra đồng thời ba điều: cache hoạt động (database chỉ bị gọi một lần), tên key đúng quy ước, và key có TTL. Thêm một test cho trường hợp Redis dừng (`redis.stop()` rồi gọi service) để chắc `CacheErrorHandler` hoạt động.

### 4.7 Đo cache có hiệu quả không

Cache chỉ đáng giá khi tỉ lệ hit cao. `RedisCacheManager` có thể ghi thống kê theo từng cache và Spring Boot Actuator đưa chúng thành metric Micrometer. Bật bằng:

```yaml
spring:
  cache:
    redis:
      enable-statistics: true     # thống kê hit, miss, put, delete theo từng cache
management:
  endpoints:
    web:
      exposure:
        include: health,metrics,prometheus
```

Sau khi bật, metric `cache.gets` có tag `result=hit` và `result=miss` cho từng tên cache, `cache.puts`, `cache.evictions`. Công thức hit ratio của cache `products` là `hit / (hit + miss)` trên cùng khoảng thời gian. Song song, Lettuce ghi độ trễ lệnh vào `lettuce.command.completion` khi có Micrometer, giúp phân biệt "Redis chậm" với "ứng dụng chậm".

Cách đọc số liệu ở ShopNow (số liệu minh hoạ): cache `products` hit 94%, mỗi request tiết kiệm khoảng 40 ms truy vấn; cache `categories` hit 99,8% vì ít đổi. Nếu một cache chỉ hit 20%, nguyên nhân thường là key quá chi tiết (chứa cả tham số phân trang, ngôn ngữ, thời gian), TTL quá ngắn so với tần suất đọc, hoặc dữ liệu bị `@CacheEvict` quá thường xuyên. Khi đó, cache đang tốn thêm một round trip mỗi request mà không giảm tải database, nên sửa key hoặc bỏ cache.

Phía Redis, kiểm tra chéo bằng `INFO stats` (`keyspace_hits`, `keyspace_misses` là tổng của cả instance, không tách theo cache) và `redis-cli --scan --pattern 'catalog:v1:products::*' | wc -l` để biết số key đang có. Số key tăng mãi mà hit ratio thấp là dấu hiệu key được tạo ra nhiều hơn được đọc lại.

## 5. Bẫy thường gặp và sự cố

### 5.1 Key có ký tự `\xac\xed` và không tìm được bằng `redis-cli`

- **Triệu chứng:** đội vận hành chạy `redis-cli --scan --pattern 'product:*'` không thấy gì, dù ứng dụng báo đã ghi; key thật hiện thành `"\xac\xed\x00\x05t\x00\x0cproduct:1001"`.
- **Nguyên nhân:** inject `RedisTemplate<Object, Object>` mặc định, dùng Java serialization cho key.
- **Phát hiện:** `redis-cli --scan | head` thấy tiền tố `\xac\xed`.
- **Khắc phục:** chuyển sang `StringRedisTemplate` hoặc template có `StringRedisSerializer` cho key; dữ liệu cũ để tự hết hạn hoặc xoá bằng `SCAN` theo tiền tố byte.
- **Phòng ngừa:** khai báo template riêng ngay từ đầu dự án; test kiểm tra tên key như mục 4.6.

### 5.2 Deploy đổi class, mọi request đọc cache đều lỗi

- **Triệu chứng:** ngay sau deploy, log tràn `SerializationException: Could not read JSON` hoặc `InvalidClassException`; tỉ lệ lỗi API tăng vọt.
- **Nguyên nhân:** value cũ trong Redis được ghi bởi phiên bản class trước (đổi tên field, đổi package, đổi `serialVersionUID`); phiên bản mới không đọc được.
- **Phát hiện:** lỗi chỉ xảy ra với key ghi trước thời điểm deploy; `TTL` của key lỗi cho thấy chúng tạo từ trước.
- **Khắc phục:** nâng tiền tố cache (`catalog:v2:`) và deploy lại; hoặc xoá các key cũ bằng `SCAN` + `UNLINK`.
- **Phòng ngừa:** đưa phiên bản vào tiền tố key; với JSON, cấu hình `ObjectMapper` bỏ qua field lạ (`FAIL_ON_UNKNOWN_PROPERTIES` tắt, mặc định trong ObjectMapper của Spring Boot) để thay đổi tương thích không làm vỡ.

### 5.3 Redis chậm 30 giây, service treo toàn bộ

- **Triệu chứng:** Redis gặp sự cố mạng ngắn; service catalog ngừng trả lời, dashboard thấy 200/200 thread Tomcat bận, database rảnh.
- **Nguyên nhân:** không đặt `spring.data.redis.timeout`, lệnh chờ tới 60 giây mặc định của Lettuce; mọi thread xử lý request đều kẹt ở cache.
- **Phát hiện:** thread dump thấy hàng trăm thread chờ trong `LettuceFutures.awaitOrCancel` hoặc `CompletableFuture.get`.
- **Khắc phục:** khởi động lại instance để giải phóng thread, cấu hình timeout và deploy.
- **Phòng ngừa:** timeout ngắn, `LoggingCacheErrorHandler`, theo dõi độ trễ Redis phía client (metric `lettuce.command.completion` khi bật Micrometer) và cảnh báo.

### 5.4 `@Cacheable` không có tác dụng

- **Triệu chứng:** database vẫn nhận truy vấn mỗi request; Redis không có key nào của cache.
- **Nguyên nhân:** quên `@EnableCaching`; hoặc method được gọi từ chính class (`this.getProduct(id)`) nên không qua proxy; hoặc method là `private`.
- **Phát hiện:** đặt breakpoint ở `CacheInterceptor`; `redis-cli MONITOR` trên môi trường dev không thấy lệnh `GET`.
- **Khắc phục:** gọi qua bean khác, tách method cache sang class riêng.
- **Phòng ngừa:** test tích hợp xác minh database chỉ bị gọi một lần (mục 4.6).

### 5.5 Cache `null` vĩnh viễn

- **Triệu chứng:** sản phẩm mới tạo không hiện trên web dù đã có trong database.
- **Nguyên nhân:** trước khi sản phẩm được tạo, có request hỏi id đó; method trả `null`, cache mặc định lưu `null` không có TTL.
- **Phát hiện:** `GET catalog:products::5001` trả giá trị null đã serialize; `TTL` là `-1`.
- **Khắc phục:** xoá key; `@CacheEvict` khi tạo sản phẩm.
- **Phòng ngừa:** luôn đặt TTL mặc định; ném exception thay vì trả `null`, hoặc chỉ cache `null` với TTL ngắn có chủ đích (bài 2.2).

## 6. Trade-off, so sánh và khi nào không dùng

| Lựa chọn | Dùng khi | Tránh khi |
|---|---|---|
| `@Cacheable` + `RedisCacheManager` | Cache kết quả đọc nguyên khối theo tham số | Cần cập nhật từng phần, cần nguyên tử |
| `StringRedisTemplate` | Bộ đếm, Hash, Sorted set, dữ liệu chuỗi | Object phức tạp mà không muốn tự chuyển đổi |
| `RedisTemplate` với JSON theo kiểu | Object cụ thể, cần đọc được bằng công cụ khác | Kiểu thay đổi liên tục giữa các bản deploy |
| Lettuce | Mặc định, đa số ứng dụng | Cần API đồng bộ đơn giản với pool rõ ràng (cân nhắc Jedis) |
| Jedis | Đội quen API đồng bộ, muốn giới hạn đồng thời bằng pool | Ứng dụng reactive (WebFlux) |

Không nên dùng Java serialization cho dữ liệu trong Redis ở bất kỳ trường hợp nào mới: khó đọc, khó đổi, và chỉ Java đọc được.

## 7. Góc phỏng vấn

:::interview "`RedisTemplate` và `StringRedisTemplate` khác nhau thế nào? Vì sao key có ký tự `\xac\xed`?"
`StringRedisTemplate` dùng `StringRedisSerializer` cho key và value, dữ liệu đọc được bằng `redis-cli` và ngôn ngữ khác. `RedisTemplate<Object, Object>` mặc định dùng Java serialization, nên key và value có header `\xac\xed` của Java serialization, khó tìm, khó đọc, vỡ khi đổi class. Cấu hình đúng: key luôn là chuỗi, value là JSON theo kiểu cụ thể. Bị trừ điểm: không biết serializer mặc định là gì.
:::

:::interview "Lettuce và Jedis khác nhau thế nào? Cấu hình timeout và pool ra sao?"
Lettuce dựa trên Netty, bất đồng bộ, một kết nối dùng chung cho nhiều thread; chỉ cần pool khi dùng lệnh chặn hoặc transaction. Jedis đồng bộ, mỗi kết nối một thread tại một thời điểm, bắt buộc pool. Mặc định Lettuce chờ lệnh tới 60 giây nếu không đặt `spring.data.redis.timeout`; nên đặt vài trăm ms cho cache, kèm `connect-timeout` và `CacheErrorHandler` để Redis lỗi không làm treo service.
:::

## Key takeaways

- Spring Boot dùng Lettuce với một kết nối chung; luôn đặt `spring.data.redis.timeout`, mặc định 60 giây là quá dài.
- Key dùng `StringRedisSerializer`, value dùng JSON theo kiểu; tránh Java serialization mặc định.
- `RedisCacheConfiguration` mặc định không có TTL và cho cache `null`; đặt TTL, tiền tố có phiên bản.
- `@Cacheable` chạy qua proxy: gọi từ chính class thì không cache; `sync = true` chỉ đồng bộ trong một JVM.
- Cấu hình `CacheErrorHandler` để Redis lỗi không làm sập service, và test bằng Testcontainers.
