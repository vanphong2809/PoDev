---
id: art-spring-cache-abstraction
slug: spring-cache-abstraction
title: "Cache trong Spring: @Cacheable, @CacheEvict, Caffeine và những bẫy của proxy"
summary: "@Cacheable hoạt động qua proxy ra sao, key được sinh thế nào, chọn Caffeine hay Redis, đặt TTL và giới hạn, xoá cache khi dữ liệu đổi, chống dồn request, và các bẫy trùng key, self-invocation."
topic: spring
subtopic: "Spring Boot"
level: basic
readTimeMin: 30
tags: [cache, cacheable, cache-evict, caffeine, spring-cache, ttl]
updatedAt: 2026-11-28
relatedQuestions: [q-spring-55, q-spring-56]
relatedArticles: [spring-aop-proxy, spring-bean-scope-lifecycle]
---

Trang chi tiết sản phẩm được mở hàng trăm lần mỗi giây, trong khi giá và mô tả chỉ đổi vài lần mỗi ngày. Đọc database cho mỗi lần mở là lãng phí. Spring cho phép thêm cache chỉ bằng một annotation `@Cacheable`, và chính sự dễ dàng đó gây ra nhiều lỗi khó thấy: cache không bao giờ hết hạn, hai method dùng chung key ném `ClassCastException`, sửa object trả về là sửa luôn dữ liệu trong cache. Bài này giải thích Spring Cache hoạt động thế nào và cách dùng nó an toàn.

## 1. Tổng quan: Spring Cache là gì và tại sao cần

Mục này trả lời: cache giải quyết vấn đề gì, Spring Cache abstraction là gì, và khi nào không nên thêm cache.

### 1.1 Vấn đề cần giải quyết

Trang sản phẩm của **ShopNow** gọi `ProductService.getProduct(id)`, mỗi lần chạy 3 câu SQL (sản phẩm, biến thể, danh mục), tổng khoảng 15 ms. Ngày thường không sao. Khi một sản phẩm lên trang chủ trong đợt khuyến mãi, nó nhận 800 lượt xem mỗi giây: 2.400 câu SQL mỗi giây chỉ cho một sản phẩm có dữ liệu không đổi, connection pool 20 connection bị chiếm gần hết, các API khác chậm theo.

Đội thêm `@Cacheable` và gặp ba lỗi tiếp theo:

- Admin sửa giá từ 199.000 lên 249.000 đồng, nhưng trang sản phẩm vẫn hiện giá cũ suốt nhiều giờ, cho tới khi khởi động lại service.
- Một method mới `getStock(id)` cũng dùng `@Cacheable("products")`; ngay sau deploy, API tồn kho ném `ClassCastException: Product cannot be cast to Stock`.
- Một bạn gọi `getProduct(id)` trong code tính khuyến mãi rồi gán `product.setPrice(0)` trên object nhận được để tính thử. Từ lúc đó trang sản phẩm hiện giá 0 đồng.

### 1.2 Spring Cache là gì

**Cache** là nơi lưu tạm kết quả của một thao tác tốn kém để lần sau dùng lại, thay vì tính lại. Đổi lại, dữ liệu trong cache có thể **cũ** so với nguồn gốc.

**Spring Cache abstraction** là lớp trừu tượng của Spring cho phép thêm cache vào method bằng annotation, **không** ràng buộc với một thư viện cache cụ thể. Bạn viết `@Cacheable("products")`; bên dưới có thể là Caffeine (cache trong bộ nhớ JVM), Redis (cache dùng chung giữa các instance), hay một `ConcurrentHashMap` đơn giản. Đổi thư viện chỉ cần đổi cấu hình.

Cơ chế cốt lõi: Spring bọc bean bằng **proxy**. Khi method có `@Cacheable` được gọi, proxy tính **key** từ tham số, tra cache; có thì trả luôn (method không chạy), không có thì gọi method thật rồi lưu kết quả.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới cô lễ tân ở quầy thông tin của trung tâm thương mại. Lần đầu khách hỏi "cửa hàng X ở tầng mấy", cô gọi điện lên phòng quản lý (method thật, tốn thời gian) rồi ghi câu trả lời vào sổ tay (cache). Những khách sau hỏi cùng câu, cô đọc sổ tay trả lời ngay. Cô ghi theo **câu hỏi** (key), nên hai câu hỏi khác nhau mà cô ghi chung một dòng thì sẽ trả lời nhầm.

Phép so sánh đúng ở chỗ "hỏi lần đầu thì tra nguồn, lần sau đọc sổ". Nó thiếu hai điểm quan trọng: khi cửa hàng X chuyển tầng, phải có ai đó **gạch dòng cũ trong sổ** (evict), nếu không cô sẽ trả lời sai mãi; và cô chỉ đọc sổ khi khách hỏi **cô** (qua proxy), còn đồng nghiệp tự hỏi nhau trong phòng (gọi qua `this`) thì không dùng sổ.

**Vị trí trong hệ thống.**

```text
 Controller ──▶ [Proxy của ProductService] ──hit──▶ trả kết quả từ cache
                      │ miss                         ▲
                      ▼                              │ lưu
                ProductService.getProduct() ──▶ Database
                      │
               CacheManager ──▶ Caffeine (trong JVM)  hoặc  Redis (dùng chung)
```

### 1.3 Dùng để làm gì

- **Dữ liệu đọc nhiều, đổi ít:** chi tiết sản phẩm, danh mục, cấu hình phí vận chuyển, bảng tỉnh thành.
- **Kết quả tính toán tốn kém:** giá sau khi áp nhiều quy tắc khuyến mãi, cây danh mục dựng từ nhiều bảng.
- **Gọi API bên ngoài chậm hoặc tính phí theo lượt:** tỉ giá ngoại tệ, thông tin địa chỉ từ dịch vụ bản đồ.
- **Giảm tải đột biến:** một sản phẩm nóng nhận hàng trăm lượt mỗi giây.

### 1.4 Vì sao chọn Spring Cache (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Tự viết `Map` trong service | Không cần gì thêm | Không giới hạn kích thước, không hết hạn, không đa luồng đúng nếu dùng `HashMap` | Gần như không bao giờ |
| **Spring Cache + Caffeine** | Annotation gọn, nhanh nhất (trong JVM), có giới hạn kích thước và TTL | Mỗi instance một bản, không đồng bộ giữa các pod | Dữ liệu chấp nhận cũ vài phút, đọc rất nhiều |
| Spring Cache + Redis | Dùng chung giữa các instance, sống qua lần khởi động lại | Mỗi lần đọc đi qua mạng (~0,5–1 ms), cần vận hành Redis, phải serialize | Nhiều instance cần thấy cùng một dữ liệu, dữ liệu lớn |
| Gọi thẳng API của Caffeine/Redis | Kiểm soát đầy đủ (load theo lô, refresh nền) | Code dài hơn, lặp lại | Logic cache phức tạp mà annotation không diễn đạt được |

**Khi nào không nên thêm cache:**

- **Dữ liệu phải luôn mới nhất:** tồn kho khi đặt hàng, số dư ví, trạng thái thanh toán. Đọc từ cache cũ ở đây là bán vượt hoặc trừ tiền sai.
- **Truy vấn đã đủ nhanh hoặc ít gọi:** cache thêm một nơi có thể sai mà không đổi được gì đáng kể. Đo trước, cache sau.
- **Dữ liệu theo từng người dùng, mỗi người xem ít lần:** tỉ lệ trúng cache thấp, tốn bộ nhớ mà không giảm tải.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [IoC và Dependency Injection](spring-ioc-di) (bean). Bài [Spring AOP và proxy](spring-aop-proxy) giúp hiểu sâu mục 3.1, nhưng không bắt buộc.

- **Mục 2**: thuật ngữ và mô hình tư duy "key, giá trị, vòng đời".
- **Mục 3**: proxy xử lý `@Cacheable`, `@CachePut`, `@CacheEvict` thế nào; key được sinh ra sao; `CacheManager` nào được chọn; giá trị được lưu theo tham chiếu hay bản sao; `sync` chống dồn request ra sao.
- **Mục 4**: cache chi tiết sản phẩm với Caffeine có TTL, xoá cache khi admin sửa giá, cấu hình nhiều cache, chuyển sang Redis, đo tỉ lệ trúng, test.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn thêm được cache có giới hạn và hết hạn, xoá đúng lúc dữ liệu đổi, và tránh được ba lỗi của ShopNow.

## 2. Khái niệm nền và thuật ngữ

Mục này gom thuật ngữ của Spring Cache và đưa ra mô hình tư duy về key, giá trị và vòng đời của một mục trong cache.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Cache hit / miss** | Tìm thấy / không tìm thấy giá trị trong cache | Hit: không gọi database |
| **Hit ratio** | Tỉ lệ lượt đọc trúng cache | 95% |
| **`CacheManager`** | Thành phần quản lý các cache có tên | `CaffeineCacheManager`, `RedisCacheManager` |
| **Cache name** | Tên một vùng cache, mỗi vùng là một map riêng | `"products"`, `"categories"` |
| **Key** | Khoá tra cứu trong một cache, mặc định sinh từ tham số method | `42` cho `getProduct(42)` |
| **TTL** (time to live) | Thời gian một mục được giữ trước khi tự hết hạn | 10 phút |
| **Eviction** | Loại bỏ mục khỏi cache: do hết hạn, do đầy, hoặc do bạn chủ động xoá | `@CacheEvict` |
| **Cache-aside** | Mẫu "đọc cache, thiếu thì đọc nguồn rồi ghi cache"; chính là cách `@Cacheable` làm | |
| **Cache stampede** | Nhiều request cùng miss một key và cùng đổ về database | Ngay sau khi mục nóng hết hạn |
| **SpEL** | Ngôn ngữ biểu thức của Spring, dùng trong `key`, `condition`, `unless` | `key = "#id"`, `unless = "#result == null"` |

**Bốn annotation chính:**

| Annotation | Làm gì | Method thật có chạy không |
|---|---|---|
| `@Cacheable` | Có trong cache thì trả luôn; không có thì chạy method và lưu kết quả | Chỉ khi miss |
| `@CachePut` | Luôn chạy method và ghi đè kết quả vào cache | Luôn luôn |
| `@CacheEvict` | Xoá một key (hoặc cả cache với `allEntries = true`) | Luôn luôn |
| `@Caching` | Gom nhiều annotation trên trên một method | Theo từng annotation |

**Mô hình tư duy: mỗi mục cache có ba câu hỏi.**

```text
 1. Key là gì?            sinh từ tham số; hai thứ khác nhau không được trùng key
 2. Giá trị là gì?        tham chiếu tới object (Caffeine) hay bản sao đã serialize (Redis)
 3. Khi nào hết hiệu lực? TTL, giới hạn kích thước, hoặc @CacheEvict khi dữ liệu nguồn đổi
        │
        └─ Ba lỗi của ShopNow: (3) không có TTL/evict, (1) trùng key, (2) sửa tham chiếu
```

## 3. Cơ chế hoạt động

Mục này đi qua năm cơ chế: proxy xử lý các annotation cache thế nào, key được sinh ra sao, Spring Boot chọn `CacheManager` nào, giá trị được lưu ra sao, và `sync = true` chống dồn request thế nào.

### 3.1 Proxy xử lý `@Cacheable`

`@EnableCaching` khiến Spring đăng ký một interceptor (`CacheInterceptor`) và bọc mọi bean có annotation cache bằng proxy, cùng cơ chế với `@Transactional`. Sơ đồ dưới đây theo hai lượt xem cùng một sản phẩm của ShopNow, rồi một lần admin sửa giá.

```flow
title: @Cacheable và @CacheEvict qua proxy
actors: Controller, Proxy (CacheInterceptor), Caffeine cache, ProductService + DB
Controller -> Proxy (CacheInterceptor): getProduct(42) | Lượt xem đầu tiên.
Proxy (CacheInterceptor) -> Caffeine cache: get("products", key=42) | Key mặc định chính là tham số duy nhất.
Caffeine cache --> Proxy (CacheInterceptor): miss
Proxy (CacheInterceptor) -> ProductService + DB: gọi method thật, 3 câu SQL | Khoảng 15 ms.
Proxy (CacheInterceptor) -> Caffeine cache: put(42, product) | Lưu tham chiếu tới object, TTL 10 phút.
Controller -> Proxy (CacheInterceptor): getProduct(42) | Lượt xem thứ hai.
Proxy (CacheInterceptor) -> Caffeine cache: get(42)
Caffeine cache --> Controller: product (hit) | Method thật không chạy, không có SQL.
Controller -> Proxy (CacheInterceptor): updatePrice(42, 249000) có @CacheEvict | Admin sửa giá.
Proxy (CacheInterceptor) -> ProductService + DB: UPDATE products ...
Proxy (CacheInterceptor) -> Caffeine cache: evict(42) | Mặc định xoá SAU khi method chạy xong không lỗi.
```

Các bước của `CacheInterceptor` cho `@Cacheable` (rút gọn):

1. Đọc metadata của method: tên cache, cách sinh key, `condition`, `unless`, `sync`.
2. Đánh giá `condition` (nếu có) trên tham số; sai thì bỏ qua cache, gọi thẳng method.
3. Sinh key (mục 3.2).
4. Tra từng cache theo tên. **Hit:** trả giá trị, xong. Với kiểu trả về `Optional`, Spring bọc lại giá trị đã lưu thành `Optional`.
5. **Miss:** gọi method thật.
6. Đánh giá `unless` trên kết quả (`#result`); đúng thì **không** lưu.
7. Lưu kết quả vào cache với key đó.

Với `@CacheEvict`, mặc định việc xoá diễn ra **sau** khi method chạy xong mà không ném exception; `beforeInvocation = true` cho xoá trước (kể cả khi method lỗi).

Vì đi qua proxy, cache có cùng giới hạn với `@Transactional`: **gọi qua `this` không đi qua cache**. Đã chạy thử: gọi `getProduct` hai lần qua một method khác trong cùng service, method thật chạy cả hai lần. Method `private`, `final` cũng không được bọc.

**Kiểu trả về bất đồng bộ.** Từ Spring Framework 6.1, `@Cacheable` hỗ trợ method trả `CompletableFuture`, `Mono`, `Flux`: Spring lưu giá trị khi future hoàn thành, không lưu chính object future.

**Hệ quả thực tế:** đặt `@Cacheable` trên method public của bean được gọi từ bean khác, và dùng `@CacheEvict`/`@CachePut` trên mọi đường ghi dữ liệu nguồn.

### 3.2 Key được sinh ra thế nào

Không ghi `key`, Spring dùng `SimpleKeyGenerator`:

| Tham số method | Key |
|---|---|
| Không có tham số | `SimpleKey.EMPTY` |
| Một tham số | Chính tham số đó (`42`) |
| Nhiều tham số | `SimpleKey(42, "vi")` so sánh theo mọi phần tử |

Hai điều suy ra từ bảng này:

1. **Key không chứa tên method.** Hai method cùng tên cache và cùng tham số `42` sẽ đọc ghi **cùng một mục**. Đó là lỗi thứ hai của ShopNow: `getProduct(42)` lưu `Product`, rồi `getStock(42)` (cùng cache `"products"`) đọc ra `Product` và Spring ép kiểu sang `Stock`. Đã chạy thử: `ClassCastException: Product cannot be cast to Stock`.
2. **Key dựa vào `equals`/`hashCode` của tham số.** Tham số là object tự viết không override `equals`/`hashCode` thì mỗi lần gọi là một key mới, cache không bao giờ trúng và chỉ phình to.

Ghi key tường minh bằng SpEL khi cần:

```text
@Cacheable(cacheNames = "products", key = "#id")                     // chỉ dùng id
@Cacheable(cacheNames = "prices", key = "#productId + ':' + #currency") // ghép nhiều tham số
@Cacheable(cacheNames = "search", key = "#query.normalized()")       // gọi method trên tham số
```

Tham chiếu tham số bằng tên (`#id`) cần tên tham số có trong bytecode (cờ `-parameters`, mặc định với `spring-boot-starter-parent`); cách viết `#p0`, `#a0` dùng chỉ số, không phụ thuộc cờ đó.

**Hệ quả thực tế:** mỗi loại dữ liệu một tên cache riêng (`products`, `stocks`), và key chỉ gồm những tham số thực sự ảnh hưởng tới kết quả.

### 3.3 Spring Boot chọn `CacheManager` nào

Có `@EnableCaching` mà không tự khai báo `CacheManager`, Spring Boot dò theo thứ tự các thư viện có trên classpath (rút gọn): JCache (JSR-107), Hazelcast, Couchbase, Infinispan, **Redis**, **Caffeine**, Cache2k, cuối cùng là **Simple**. Thuộc tính `spring.cache.type` ép chọn một loại cụ thể.

Ba trường hợp hay gặp:

| Trên classpath | `CacheManager` | Giới hạn kích thước, TTL |
|---|---|---|
| Không có thư viện cache nào | `ConcurrentMapCacheManager` (Simple) | **Không có**: mục sống mãi, cache phình mãi |
| `caffeine` | `CaffeineCacheManager` (đã kiểm tra trên Boot 3.4.9) | Có, qua `spring.cache.caffeine.spec` |
| `spring-boot-starter-data-redis` | `RedisCacheManager` | TTL qua `spring.cache.redis.time-to-live` |

Trường hợp đầu là nguồn gốc của lỗi thứ nhất ở ShopNow: dự án ban đầu chỉ có `spring-boot-starter-cache`, Spring Boot dùng `ConcurrentHashMap`. Mục không bao giờ hết hạn; không có `@CacheEvict` nên giá cũ sống tới lần khởi động lại; và trên một service có nhiều sản phẩm, map phình tới khi heap đầy.

Có cả Redis lẫn Caffeine trên classpath (ví dụ Redis dùng cho việc khác) thì Redis được chọn trước. Ghi rõ `spring.cache.type` để không phụ thuộc thứ tự dò.

**Hệ quả thực tế:** không bao giờ để Spring Boot rơi về `Simple` trên production. Thêm Caffeine hoặc Redis, cấu hình TTL và giới hạn kích thước, và ghi rõ `spring.cache.type`.

### 3.4 Giá trị được lưu theo tham chiếu hay bản sao

Đây là khác biệt lớn nhất giữa cache trong JVM và cache qua mạng:

- **Caffeine, ConcurrentMap:** lưu **tham chiếu** tới object. Lần đọc sau trả về **đúng object đó**. Ai sửa object nhận được là sửa luôn bản trong cache, và mọi request sau thấy thay đổi. Đã chạy thử: lấy `Product` từ cache, gán `price = 0`, lần đọc tiếp theo trả về giá 0. Đó là lỗi thứ ba của ShopNow.
- **Redis:** lưu **bản sao đã serialize** (JSON hoặc Java serialization). Mỗi lần đọc tạo object mới; sửa object không ảnh hưởng cache. Đổi lại, mỗi lần đọc tốn thời gian deserialize, và class phải serialize được.

Cách an toàn cho cả hai: **chỉ cache object bất biến**. Record với field là kiểu bất biến (`String`, `long`, `List.copyOf(...)`) là lựa chọn tự nhiên.

**`null` cũng được lưu.** Mặc định `CaffeineCacheManager` và `ConcurrentMapCacheManager` cho phép lưu `null` (đã chạy thử: method trả `null` chỉ chạy một lần cho hai lần gọi). Điều này có lợi khi "không tồn tại" là câu trả lời ổn định (chống truy vấn lặp lại cho id không có), nhưng có hại khi `null` là kết quả tạm thời (dịch vụ ngoài đang lỗi). Dùng `unless = "#result == null"` để không lưu `null` khi cần.

**Hệ quả thực tế:** DTO trả về từ method `@Cacheable` phải bất biến; nếu buộc phải dùng object mutable (entity JPA), chép sang record trước khi trả về, và đừng bao giờ cache entity đang được quản lý.

### 3.5 `sync = true` và cache stampede

Khi mục của một sản phẩm nóng hết hạn, 800 request trong giây đó cùng miss và cùng gọi method thật: 800 lần 3 câu SQL cùng lúc. Đây gọi là **cache stampede**.

`@Cacheable(sync = true)` yêu cầu cache provider chỉ cho **một** thread tính giá trị cho một key, các thread khác chờ kết quả đó:

1. Thread đầu tiên miss, provider đánh dấu key đang được tính (với Caffeine: `cache.get(key, mappingFunction)`, Caffeine tự khoá theo key).
2. Các thread sau cùng key chờ, không gọi method.
3. Thread đầu tính xong, lưu; mọi thread đang chờ nhận cùng giá trị.

Đã chạy thử: 10 thread gọi cùng lúc method `sync = true` mất 200 ms, method thật chỉ chạy **một lần**.

Giới hạn:

- Chỉ dùng được với **một** tên cache, và không đi cùng `unless`.
- Khoá chỉ có tác dụng **trong một JVM**. Với 10 instance, vẫn có tới 10 lời gọi tới database. Với Redis, chống stampede giữa nhiều instance cần cơ chế riêng (khoá phân tán, làm mới trước khi hết hạn).
- Thread chờ bị chặn suốt thời gian tính; nếu method thật chậm 5 giây, mọi request cùng key chờ 5 giây.

**Hệ quả thực tế:** bật `sync = true` cho dữ liệu nóng và tốn kém; kết hợp với TTL có độ lệch ngẫu nhiên hoặc làm mới nền (`refreshAfterWrite` của Caffeine, dùng qua API trực tiếp) khi tải rất cao.

## 4. Sử dụng trong thực tế

Mục này sửa ba lỗi của ShopNow ở mục 1.1 và thêm các tình huống hay gặp. Code dùng Java 21, Spring Boot 3.4 với `spring-boot-starter-cache` và `com.github.ben-manes.caffeine:caffeine`; các hành vi đã chạy thử.

### 4.1 Cache chi tiết sản phẩm với Caffeine, có giới hạn và TTL

Bối cảnh: lỗi thứ nhất. Thay cache mặc định không giới hạn bằng Caffeine có giới hạn kích thước và thời gian sống.

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-cache</artifactId>
</dependency>
<dependency>
  <groupId>com.github.ben-manes.caffeine</groupId>
  <artifactId>caffeine</artifactId>
</dependency>
```

```yaml
spring:
  cache:
    type: caffeine                                  # không phụ thuộc thứ tự dò classpath
    cache-names: products, categories
    caffeine:
      spec: maximumSize=10000,expireAfterWrite=10m,recordStats
```

```java
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableCaching
class CacheConfig {}
```

```java
import java.util.List;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

public record ProductView(long id, String name, long priceVnd, List<String> variantSkus) {
    public ProductView { variantSkus = List.copyOf(variantSkus); }   // bất biến: an toàn khi dùng chung
}

@Service
public class ProductQueryService {
    private final ProductRepository repository;

    public ProductQueryService(ProductRepository repository) { this.repository = repository; }

    @Cacheable(cacheNames = "products", key = "#id", sync = true)
    public ProductView getProduct(long id) {
        Product p = repository.findWithVariants(id).orElseThrow(() -> new ProductNotFoundException(id));
        return new ProductView(p.getId(), p.getName(), p.getPriceVnd(),
                p.getVariants().stream().map(Variant::getSku).toList());
    }
}
```

Các quyết định:

- **`maximumSize=10000`**: giới hạn số mục; Caffeine loại mục ít dùng nhất (thuật toán W-TinyLFU) khi đầy. Ước lượng bộ nhớ: 10.000 mục × khoảng 2 KB mỗi `ProductView` ≈ 20 MB (số liệu minh hoạ); đo kích thước thật bằng heap dump trước khi đặt con số lớn hơn.
- **`expireAfterWrite=10m`**: giới hạn độ cũ tối đa. Kể cả khi quên evict ở đâu đó, dữ liệu sai không sống quá 10 phút.
- **`recordStats`**: bật thống kê để Actuator xuất metric (mục 4.5).
- **`ProductView` là record bất biến**, không phải entity: sửa lỗi thứ ba. Constructor gọn `List.copyOf` bảo đảm list bên trong cũng không sửa được.
- **`sync = true`**: sản phẩm nóng hết hạn không làm hàng trăm request cùng xuống database.
- **Exception không được cache**: `ProductNotFoundException` ném ra thì không có gì được lưu, lần sau method lại chạy.

**Cách kiểm chứng:** bật log SQL (`logging.level.org.hibernate.SQL=DEBUG`), gọi API sản phẩm hai lần, lần thứ hai không có SQL; đợi quá TTL (hoặc dùng `Ticker` giả trong test với API Caffeine) để thấy SQL quay lại.

### 4.2 Xoá cache khi admin sửa sản phẩm

Bối cảnh: tiếp lỗi thứ nhất. TTL giới hạn độ cũ, nhưng admin sửa giá muốn thấy ngay. Mọi đường ghi dữ liệu nguồn phải xoá (hoặc cập nhật) mục cache tương ứng.

```java
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProductAdminService {

    @Transactional
    @CacheEvict(cacheNames = "products", key = "#id")          // xoá sau khi method chạy xong không lỗi
    public void updatePrice(long id, long newPriceVnd) {
        Product p = repository.findById(id).orElseThrow();
        p.setPriceVnd(newPriceVnd);
    }

    @Transactional
    @Caching(evict = {
        @CacheEvict(cacheNames = "products", key = "#id"),
        @CacheEvict(cacheNames = "categories", allEntries = true)   // cây danh mục có đếm số sản phẩm
    })
    public void moveToCategory(long id, long categoryId) { ... }
}
```

**Thứ tự giữa evict và commit.** Hai proxy (`@Transactional` và cache) cùng bọc method. Thứ tự mặc định phụ thuộc thứ tự của các advisor; nếu cache evict chạy **trước** khi transaction commit, có một khoảng hở nhỏ: request khác đọc database (vẫn thấy giá cũ vì chưa commit), lưu lại giá cũ vào cache, và giá cũ sống thêm 10 phút. Hai cách bịt khoảng hở:

- Bọc `CacheManager` bằng `TransactionAwareCacheManagerProxy`: thao tác put/evict trong transaction được hoãn tới **sau khi commit**.
- Xoá cache trong `@TransactionalEventListener(phase = AFTER_COMMIT)` thay vì bằng annotation trên method ghi.

```java
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.cache.transaction.TransactionAwareCacheManagerProxy;
import org.springframework.context.annotation.Bean;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;

@Bean
CacheManager cacheManager() {
    CaffeineCacheManager caffeine = new CaffeineCacheManager("products", "categories");
    caffeine.setCaffeine(Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(Duration.ofMinutes(10)).recordStats());
    return new TransactionAwareCacheManagerProxy(caffeine);   // put/evict chạy sau khi commit
}
```

Khi tự khai báo bean `CacheManager`, cấu hình `spring.cache.caffeine.spec` không còn áp dụng; cấu hình nằm hết trong code như trên.

**Nhiều instance.** Caffeine là cache **trong từng JVM**. ShopNow chạy 6 pod; `@CacheEvict` chỉ xoá mục ở pod nhận request sửa giá, 5 pod còn lại vẫn trả giá cũ tới khi hết TTL. Ba cách xử lý, từ đơn giản tới phức tạp:

1. Chấp nhận độ cũ tối đa bằng TTL (đặt TTL ngắn, ví dụ 1 phút, cho dữ liệu nhạy như giá).
2. Phát sự kiện "sản phẩm 42 đã đổi" qua Kafka hoặc Redis pub/sub, mỗi pod nghe và tự evict.
3. Dùng cache dùng chung (Redis, mục 4.4).

**Cách kiểm chứng:** test tích hợp: gọi `getProduct(42)`, gọi `updatePrice(42, ...)`, gọi lại `getProduct(42)` và khẳng định giá mới; kiểm tra thêm trường hợp `updatePrice` ném exception thì cache **không** bị xoá (vì evict chạy sau khi method thành công).

### 4.3 Mỗi loại dữ liệu một cache, TTL riêng

Bối cảnh: lỗi thứ hai và nhu cầu mới. Tồn kho hiển thị trên trang sản phẩm chỉ chấp nhận cũ 30 giây, cây danh mục cũ 1 giờ cũng được.

```java
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;

@Bean
CacheManager cacheManager() {
    CaffeineCacheManager manager = new CaffeineCacheManager();
    manager.registerCustomCache("products",
            Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(Duration.ofMinutes(10)).recordStats().build());
    manager.registerCustomCache("stockDisplay",
            Caffeine.newBuilder().maximumSize(50_000).expireAfterWrite(Duration.ofSeconds(30)).recordStats().build());
    manager.registerCustomCache("categoryTree",
            Caffeine.newBuilder().maximumSize(10).expireAfterWrite(Duration.ofHours(1)).recordStats().build());
    manager.setAllowNullValues(false);              // không lưu null ở bất kỳ cache nào
    return manager;
}
```

```java
@Cacheable(cacheNames = "stockDisplay", key = "#productId")      // tên cache riêng: không đụng "products"
public StockView getStockForDisplay(long productId) { ... }
```

`registerCustomCache` (Spring 5.2.8+) cho mỗi cache cấu hình riêng. Cache `stockDisplay` chỉ dùng để **hiển thị** "còn hàng / sắp hết"; khi đặt hàng, tồn kho luôn được kiểm tra trực tiếp trên database bằng câu `UPDATE` có điều kiện (xem bài JdbcClient), không qua cache.

`setAllowNullValues(false)` khiến Spring ném exception nếu method `@Cacheable` trả `null`. Đây là lựa chọn có chủ đích: method tra cứu nên trả `Optional` hoặc ném "không tìm thấy" thay vì `null`.

### 4.4 Chuyển sang Redis khi cần cache dùng chung

Bối cảnh: dữ liệu giá cần mọi pod thấy giống nhau ngay sau khi sửa. Thay Caffeine bằng Redis mà không đổi code service.

```yaml
spring:
  cache:
    type: redis
    redis:
      time-to-live: 10m
      key-prefix: "shopnow:cache:"
      cache-null-values: false
  data:
    redis:
      host: redis
      port: 6379
```

```java
import java.time.Duration;
import org.springframework.boot.autoconfigure.cache.RedisCacheManagerBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;

@Bean
RedisCacheManagerBuilderCustomizer redisCacheCustomizer() {
    RedisCacheConfiguration json = RedisCacheConfiguration.defaultCacheConfig()
            .serializeValuesWith(SerializationPair.fromSerializer(new GenericJackson2JsonRedisSerializer()));
    return builder -> builder
            .cacheDefaults(json.entryTtl(Duration.ofMinutes(10)))
            .withCacheConfiguration("stockDisplay", json.entryTtl(Duration.ofSeconds(30)));
}
```

Các điểm khác với Caffeine:

- **Serialize:** mặc định Redis cache dùng Java serialization (class phải implement `Serializable`, dữ liệu khó đọc khi debug). JSON dễ đọc hơn; `GenericJackson2JsonRedisSerializer` lưu kèm tên class để đọc lại đúng kiểu, nên đổi tên hoặc package của DTO sẽ làm dữ liệu cũ trong cache không đọc được: xoá cache khi deploy thay đổi như vậy, hoặc đổi `key-prefix`.
- **Bản sao:** mỗi lần đọc là object mới, không còn bẫy sửa tham chiếu, nhưng mỗi lần đọc tốn đi về mạng.
- **`@CacheEvict` có tác dụng cho mọi pod**, vì chỉ có một cache.
- **`sync = true`** vẫn chỉ khoá trong JVM.
- **Redis lỗi:** mặc định exception từ cache làm request lỗi theo. Khai báo `CacheErrorHandler` (implement `CachingConfigurer.errorHandler()`) để log rồi coi như miss, giúp ứng dụng vẫn chạy (chậm hơn) khi Redis có sự cố.

Chủ đề Redis có bài chi tiết về Spring Data Redis và các chiến lược cache với Redis.

### 4.5 Đo tỉ lệ trúng cache

Bối cảnh: đội muốn biết cache có thật sự giúp không, và TTL 10 phút có hợp lý không.

Với `recordStats` (Caffeine) và Actuator, Spring Boot tự đăng ký metric cho mọi cache mà `CacheManager` biết lúc khởi động:

```text
cache.gets{cache="products", result="hit"}     số lần trúng
cache.gets{cache="products", result="miss"}    số lần trượt
cache.evictions{cache="products"}              số mục bị loại do đầy
cache.size{cache="products"}                   số mục hiện có
```

Tỉ lệ trúng = hit / (hit + miss). Đọc kết quả:

| Quan sát | Ý nghĩa | Hành động |
|---|---|---|
| Hit ratio cao (> 90%), database giảm tải rõ | Cache đang hiệu quả | Giữ nguyên |
| Hit ratio thấp, `size` luôn chạm `maximumSize`, evictions cao | Cache quá nhỏ so với tập dữ liệu nóng | Tăng `maximumSize` nếu bộ nhớ cho phép |
| Hit ratio thấp, `size` nhỏ | Key quá đa dạng (key chứa tham số thừa) hoặc TTL quá ngắn | Rà lại key, tăng TTL |
| Hit ratio gần 0 | Key không bao giờ trùng (tham số thiếu `equals`/`hashCode`), hoặc gọi qua `this` | Sửa key hoặc cách gọi |

Cache được tạo động (không khai báo tên trước, Spring tạo khi lần đầu dùng) không được đăng ký metric tự động; khai báo `cache-names` hoặc `registerCustomCache` để chắc chắn có metric.

### 4.6 Test hành vi cache

Bối cảnh: lỗi cache (trùng key, quên evict) không hiện trong test unit thông thường vì test không đi qua proxy.

```java
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest
class ProductCacheTest {
    @Autowired ProductQueryService query;
    @Autowired ProductAdminService admin;
    @MockitoBean ProductRepository repository;               // Spring Boot 3.4+: thay cho @MockBean

    @Test
    void second_read_hits_cache_and_update_evicts() {
        when(repository.findWithVariants(42L)).thenReturn(Optional.of(product(42, 199_000)));
        when(repository.findById(42L)).thenReturn(Optional.of(product(42, 199_000)));

        query.getProduct(42);
        query.getProduct(42);
        verify(repository, times(1)).findWithVariants(42L);   // lần hai trúng cache

        admin.updatePrice(42, 249_000);
        query.getProduct(42);
        verify(repository, times(2)).findWithVariants(42L);   // sau evict phải đọc lại
    }
}
```

Test này đi qua proxy thật nên bắt được: quên `@EnableCaching`, gọi qua `this`, key sai, thiếu evict. Giữa các test, cache vẫn giữ dữ liệu (cùng context); dọn bằng `cacheManager.getCacheNames().forEach(n -> cacheManager.getCache(n).clear())` trong `@BeforeEach` để các test không ảnh hưởng nhau.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều qua được compiler; phần lớn chỉ lộ ra trên production khi có dữ liệu và tải thật.

### 5.1 Cache không giới hạn, không hết hạn

- **Triệu chứng:** dữ liệu cũ hiển thị nhiều giờ; heap tăng dần theo thời gian chạy; khởi động lại thì hết.
- **Nguyên nhân:** không có thư viện cache trên classpath nên Spring Boot dùng `ConcurrentMapCacheManager`; hoặc Caffeine không có `maximumSize`/`expireAfterWrite` (mục 3.3).
- **Cách phát hiện:** log khởi động hoặc endpoint `/actuator/caches` cho thấy loại `CacheManager`; heap dump có `ConcurrentHashMap` lớn trong `ConcurrentMapCache`.
- **Cách sửa:** thêm Caffeine hoặc Redis, ghi rõ `spring.cache.type`, luôn đặt giới hạn kích thước và TTL.

### 5.2 Hai method dùng chung tên cache và key

- **Triệu chứng:** `ClassCastException` ngay sau khi thêm một method `@Cacheable` mới; hoặc tệ hơn, trả nhầm dữ liệu cùng kiểu (giá sản phẩm A cho sản phẩm B).
- **Nguyên nhân:** key mặc định không chứa tên method; hai method cùng cache và cùng tham số dùng chung một mục (mục 3.2, đã chạy thử).
- **Cách phát hiện:** grep `@Cacheable("` và tìm tên cache lặp lại trên các method khác nhau.
- **Cách sửa:** mỗi loại dữ liệu một tên cache; nếu buộc dùng chung, đưa phần phân biệt vào key (`key = "'stock:' + #id"`).

### 5.3 Sửa object lấy từ cache

- **Triệu chứng:** dữ liệu "tự thay đổi" cho mọi người dùng sau một request cụ thể; chỉ xảy ra với Caffeine, không với Redis.
- **Nguyên nhân:** cache trong JVM lưu tham chiếu; sửa object trả về là sửa bản trong cache (mục 3.4, đã chạy thử).
- **Cách phát hiện:** review chỗ gọi method `@Cacheable` có setter hoặc sửa collection trên kết quả; chuyển tạm sang Redis mà lỗi biến mất là dấu hiệu rõ.
- **Cách sửa:** cache record bất biến; không cache entity JPA; cần sửa thì chép ra bản mới.

### 5.4 `@Cacheable` không có tác dụng

- **Triệu chứng:** database vẫn nhận truy vấn mỗi lần gọi; metric cache bằng 0.
- **Nguyên nhân:** thiếu `@EnableCaching`; gọi qua `this` từ method khác trong cùng class (đã chạy thử); method `private`/`final`; object không phải bean; tham số không có `equals`/`hashCode` nên key không bao giờ trùng.
- **Cách phát hiện:** test tích hợp như mục 4.6; metric `cache.gets` không tăng nghĩa là không đi qua proxy.
- **Cách sửa:** gọi từ bean khác; dùng record làm tham số phức tạp; kiểm tra cấu hình.

:::pitfall Cache dữ liệu dùng cho quyết định ghi
Đọc tồn kho, số dư hay hạn mức từ cache để quyết định có cho đặt hàng hay không là bán vượt chờ ngày xảy ra. Cache chỉ dành cho hiển thị và dữ liệu chấp nhận cũ; mọi quyết định ghi phải kiểm tra trên nguồn dữ liệu thật, trong transaction.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi thêm cache vào service Spring.

**Caffeine hay Redis:**

| Tiêu chí | Caffeine (trong JVM) | Redis (qua mạng) |
|---|---|---|
| Độ trễ đọc | Vài trăm nano giây | Khoảng 0,5–1 ms (một lần đi về mạng) |
| Dùng chung giữa các instance | Không, mỗi pod một bản | Có |
| Sống qua lần khởi động lại | Không | Có |
| Giá trị lưu | Tham chiếu (phải bất biến) | Bản sao serialize |
| Vận hành | Không có gì thêm | Một hệ thống cần theo dõi, có thể lỗi |
| Chọn khi | Dữ liệu chấp nhận cũ theo TTL, đọc cực nhiều | Cần nhất quán giữa các pod, dữ liệu lớn |

Hai tầng (Caffeine phía trước Redis) là lựa chọn của hệ thống lớn, nhưng cần cơ chế invalidation cho cả hai tầng; chỉ làm khi đo được một tầng không đủ.

**Chiến lược giữ dữ liệu mới:**

| Cách | Độ cũ tối đa | Độ phức tạp |
|---|---|---|
| Chỉ TTL | Bằng TTL | Thấp |
| TTL + `@CacheEvict` trên đường ghi | Gần 0 với cache dùng chung; bằng TTL ở các pod khác nếu là cache cục bộ | Thấp |
| TTL + sự kiện invalidation tới mọi pod | Gần 0 | Trung bình |
| `@CachePut` cập nhật trực tiếp | Gần 0 | Dễ sai nếu method ghi không trả đúng giá trị cần cache |

**Cây quyết định nhanh:**

```text
Có nên cache kết quả method này?
├─ Dùng cho quyết định ghi (tồn kho, số dư)?      → KHÔNG cache
├─ Đã đủ nhanh hoặc ít gọi?                         → không cần
└─ Đọc nhiều, đổi ít, chấp nhận cũ một chút
    ├─ Một instance hoặc chấp nhận cũ theo TTL     → Caffeine + maximumSize + expireAfterWrite
    └─ Nhiều instance cần thấy ngay khi đổi        → Redis (hoặc Caffeine + sự kiện invalidation)
   Luôn: tên cache riêng, key tường minh, giá trị bất biến,
         @CacheEvict trên mọi đường ghi, sync=true cho key nóng, metric hit ratio
```

## 7. Góc phỏng vấn

Câu hỏi về Spring Cache thường kiểm tra bạn có hiểu nó dựa trên proxy, và có biết những chỗ cache làm hỏng tính đúng đắn.

:::interview "@Cacheable hoạt động thế nào? Vì sao có lúc nó không có tác dụng?"
**Ý chính:**

1. `@EnableCaching` đăng ký `CacheInterceptor`; bean có annotation cache được bọc proxy. Proxy sinh key từ tham số (mặc định `SimpleKeyGenerator`), tra cache; hit thì trả luôn, miss thì gọi method và lưu kết quả (trừ khi `unless` đúng).
2. Không có tác dụng khi: thiếu `@EnableCaching`; gọi qua `this`; method `private`/`final`; object không phải bean; key không bao giờ trùng vì tham số thiếu `equals`/`hashCode`.
3. `@CacheEvict` xoá sau khi method thành công; `@CachePut` luôn chạy method và ghi đè.

**Điểm cộng:** key mặc định không chứa tên method nên hai method cùng cache trùng key; Spring Boot rơi về `ConcurrentMapCacheManager` không giới hạn nếu thiếu thư viện cache; `sync = true` chống stampede trong một JVM.

**Câu trả lời bị trừ điểm:** "Spring tự biết khi nào dữ liệu thay đổi và tự xoá cache".
:::

:::interview "Cache trong JVM (Caffeine) và Redis khác nhau thế nào? Chạy 6 instance thì giữ dữ liệu nhất quán ra sao?"
**Trả lời:**

- Caffeine nhanh nhất, nhưng mỗi instance một bản, lưu tham chiếu (giá trị phải bất biến), mất khi khởi động lại. Redis dùng chung, lưu bản sao serialize, tốn một lần đi về mạng mỗi lần đọc.
- Với 6 instance và Caffeine, `@CacheEvict` chỉ xoá ở instance nhận request ghi. Lựa chọn: chấp nhận độ cũ bằng TTL ngắn; phát sự kiện invalidation (Kafka, Redis pub/sub) cho mọi instance; hoặc dùng Redis.
- Bịt khoảng hở evict trước commit bằng `TransactionAwareCacheManagerProxy` hoặc evict trong `@TransactionalEventListener(AFTER_COMMIT)`.

**Câu trả lời bị trừ điểm:** chọn Redis "vì nhanh hơn" (nó chậm hơn cache trong JVM), hoặc không nhắc tới vấn đề nhiều instance.
:::

## Key takeaways

- `@Cacheable` hoạt động qua proxy: gọi qua `this`, method `private`/`final` hay object tự `new` không được cache.
- Key mặc định chỉ từ tham số, không có tên method; mỗi loại dữ liệu dùng một tên cache riêng.
- Thiếu thư viện cache, Spring Boot dùng map không giới hạn; luôn dùng Caffeine/Redis với `maximumSize` và TTL.
- Caffeine lưu tham chiếu: chỉ cache record bất biến, không cache entity JPA.
- Đặt `@CacheEvict` trên mọi đường ghi; nhiều instance cần TTL ngắn, sự kiện invalidation hoặc Redis.
- Không dùng cache cho quyết định ghi như tồn kho, số dư; đo hit ratio bằng metric `cache.gets`.
