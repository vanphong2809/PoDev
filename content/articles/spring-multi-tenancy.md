---
id: art-spring-multi-tenancy
slug: spring-multi-tenancy
title: "Multi-tenant SaaS với Spring Boot: tách dữ liệu theo tenant, Hibernate, RLS và rò rỉ"
summary: "Kiến trúc multi-tenant SaaS trên Spring Boot 3, Hibernate 6 và PostgreSQL: chọn silo/bridge/pool hay mô hình lai, phòng thủ hai lớp (@TenantId + RLS FORCE), chặn rò rỉ qua thread/cache/async và vận hành ở quy mô nghìn tenant."
topic: spring
subtopic: "Data JPA"
level: expert
readTimeMin: 30
tags: [multi-tenancy, saas, hibernate, row-level-security, tenant-isolation, postgresql]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-47, q-spring-48]
relatedArticles: [spring-data-jpa-queries, spring-transactional, spring-concurrency-models, authorization-models]
---

Trong một sản phẩm SaaS, sự cố tồi tệ nhất không phải là downtime 15 phút, mà là khách hàng A nhìn thấy đơn hàng hay bảng giá của khách hàng B. Chỉ một câu native SQL quên `WHERE tenant_id`, một key `@Cacheable` không có mã tenant hay một thread trong pool sót lại `ThreadLocal` của request trước cũng đủ biến thành sự cố bảo mật phải thông báo toàn bộ khách hàng. Bài này đi thẳng từ cách chọn mô hình lưu trữ cho tới triển khai phòng thủ nhiều lớp trong **Spring Boot 3 + Hibernate 6 + PostgreSQL RLS** và vận hành khi hệ thống vượt hàng nghìn tenant.

*(Đã chọn xong mô hình bảng chung hay database riêng? Bạn có thể nhảy thẳng sang Mục 2.2 cho PostgreSQL RLS, Mục 3.2–3.5 cho code triển khai + test cách ly tự động, và Mục 6 cho vận hành & case study rò rỉ cache.)*

## 1. Tổng quan: bài toán và bản chất của Multi-tenancy

### 1.1 Vấn đề thực tế của nền tảng SaaS

ShopNow mở rộng thành **ShopNow Commerce Cloud** — nền tảng cho người bán tự vận hành cửa hàng trực tuyến trên cùng một bộ microservice. Sau một năm, dữ liệu phân tầng rõ rệt:
- Khoảng **3.000 cửa hàng nhỏ**, mỗi cửa hàng vài trăm đơn/tháng, cần chi phí hạ tầng tối thiểu.
- **20 khách hàng doanh nghiệp**, mỗi khách hàng trăm nghìn đơn/tháng, yêu cầu hợp đồng về cách ly vật lý, sao lưu và xoá dữ liệu độc lập.

Đội kỹ thuật phải giải đồng thời bốn bài toán mà không được tách thành hai codebase khác nhau: tối ưu chi phí cho 3.020 khách hàng, đảm bảo cách ly tuyệt đối trên mọi truy vấn/job/cache, ngăn khách lớn chạy báo cáo nặng làm nghẽn 3.000 cửa hàng nhỏ (**noisy neighbor**), và hỗ trợ nâng cấp gói lên database riêng mượt mà.

### 1.2 Multi-tenancy là gì và 3 mô hình tách dữ liệu

**Multi-tenancy** là kiến trúc dùng **một bộ phần mềm duy nhất** phục vụ nhiều khách hàng độc lập (**tenant**), sao cho mỗi tenant chỉ nhìn thấy dữ liệu và cấu hình của riêng mình. Dữ liệu có thể tách theo ba mức — mức cách ly và chi phí vận hành luôn tỉ lệ nghịch với nhau:

```text
Database riêng (Silo)    Schema riêng (Bridge)     Bảng chung (Pool)
┌────────┐ ┌────────┐    ┌──────────────────┐     ┌──────────────────────┐
│ db_t1  │ │ db_t2  │    │ db               │     │ db                   │
│ orders │ │ orders │    │ ├ t1.orders      │     │ orders               │
└────────┘ └────────┘    │ └ t2.orders      │     │  tenant_id | id |... │
                         └──────────────────┘     │  t1        | 1  |    │
                                                  │  t2        | 1  |    │
                                                  └──────────────────────┘
cách ly cao, đắt   ──────────────────────────>    rẻ, cách ly bằng phần mềm
```

Kiến trúc này là nền tảng cho hầu hết sản phẩm SaaS B2B (CRM, kế toán, quản trị bán hàng), marketplace thương mại điện tử và các nền tảng dùng chung giữa nhiều công ty con trong tập đoàn. Với bài toán có cả khách nhỏ lẫn doanh nghiệp như ShopNow Commerce Cloud, câu trả lời thực chiến nhất là **mô hình lai (hybrid)**: bảng chung (*pool*) cho 3.000 cửa hàng nhỏ, database riêng (*silo*) cho 20 khách doanh nghiệp, chạy trên cùng một codebase.

## 2. Kiến trúc và cơ chế hoạt động (Defense in Depth)

Một hệ thống chỉ dựa vào việc *"lập trình viên tự nhớ thêm `WHERE tenant_id = ?`"* chắc chắn sẽ rò rỉ dữ liệu sớm hay muộn. Nguyên tắc thiết kế cốt lõi là **phòng thủ chiều sâu (defense in depth)**: mọi đường đi dữ liệu (HTTP, SQL, Cache, Kafka, S3, log, metric, job nền) đều phải mang theo tenant và có **ít nhất hai lớp kiểm soát độc lập** ở tầng dữ liệu, kèm hành vi **đóng khi lỗi (fail closed)** — thiếu tenant thì trả về rỗng hoặc ném lỗi, tuyệt đối không trả dữ liệu toàn cục.

### 2.1 Vòng đời Tenant Context và lớp phòng thủ hai tầng

Sơ đồ dưới theo dấu một request hợp lệ đi qua hai lớp cách ly độc lập giữa tầng ứng dụng (Hibernate 6) và tầng cơ sở dữ liệu (PostgreSQL RLS):

```flow
title: Vòng đời Tenant Context và phòng thủ hai lớp (Hibernate + RLS)
actors: Client, TenantFilter, Hibernate 6, PostgreSQL (RLS)
Client -> TenantFilter: GET /orders (JWT chứa claim tenant=t_102)
TenantFilter -> TenantFilter: xác thực JWT & kiểm tra user thuộc t_102 | Không tin header tuỳ ý từ client.
TenantFilter -> Hibernate 6: đặt TenantContext = t_102 và MDC tenant=t_102
Hibernate 6 -> PostgreSQL (RLS): MultiTenantConnectionProvider: set_config('app.tenant_id','t_102') | Lấy kết nối từ pool.
Hibernate 6 -> PostgreSQL (RLS): SELECT ... WHERE tenant_id = 't_102' (@TenantId) | Lớp 1: ORM tự chèn điều kiện lọc.
PostgreSQL (RLS) -> PostgreSQL (RLS): Policy RLS áp AND tenant_id = current_setting('app.tenant_id') | Lớp 2: DB tự lọc.
PostgreSQL (RLS) --> Hibernate 6: chỉ trả các dòng của t_102
Hibernate 6 -> PostgreSQL (RLS): releaseConnection(): RESET app.tenant_id rồi trả về pool | BẮT BUỘC dọn sạch!
TenantFilter -> TenantFilter: finally: xoá TenantContext và MDC | Tránh dính sang request kế tiếp trên cùng thread.
```

Đi sâu vào hai cơ chế cốt lõi của **Hibernate 6**:
- **Cột phân biệt `@TenantId` (Lớp 1):** khi mở `Session`, Hibernate gọi `CurrentTenantIdentifierResolver.resolveCurrentTenantIdentifier()`. Mọi truy vấn HQL/JPQL/Criteria (gồm cả Spring Data derived query) trên entity có `@TenantId` đều được tự động ghép `WHERE tenant_id = :tenant`; khi `persist`, trường `tenantId` được tự gán. **Hai điểm mù quan trọng:** hành vi lọc của `findById()` phụ thuộc từng phiên bản Hibernate (phải chứng minh bằng test, không đoán), và **native SQL không hề được Hibernate lọc**.
- **`MultiTenantConnectionProvider`:** mỗi khi `Session` mượn/trả kết nối, Hibernate gọi `getConnection(tenantId)` và `releaseConnection(tenantId, conn)`. Tại đây bạn có thể: chọn `DataSource` riêng (mô hình Silo), đổi schema `setSchema()` (Bridge), hoặc đặt biến phiên `app.tenant_id` (Pool + RLS). Vì HikariCP tái sử dụng kết nối giữa các tenant, **bước dọn sạch (`RESET`) trong `releaseConnection` quan trọng ngang bước thiết lập**.

### 2.2 PostgreSQL Row-Level Security (RLS): lưới chặn cuối ở tầng database

**Row-Level Security (RLS)** cho phép PostgreSQL gắn chính sách lọc dòng trực tiếp trên từng bảng. Ngay cả khi một câu native SQL quên hoàn toàn điều kiện `tenant_id`, engine database vẫn tự động ép bộ lọc:

```text
App đặt : SELECT set_config('app.tenant_id', 't_102', false)
SQL gốc : SELECT * FROM orders WHERE status = 'PAID'     (quên lọc!)
Postgres: SELECT * FROM orders WHERE status = 'PAID'
            AND tenant_id = current_setting('app.tenant_id', true)
Kết quả : chỉ thấy đúng các đơn của t_102
```

Bốn quy tắc sống còn để RLS thực sự có tác dụng (bỏ sót một quy tắc là RLS bị vô hiệu hoá ngầm):
1. **Bật đủ `ENABLE` + `FORCE` và viết cả `USING` lẫn `WITH CHECK`:** `USING` chặn đọc/sửa/xoá dòng của tenant khác; `WITH CHECK` chặn ghi nhầm một dòng mang `tenant_id` khác với tenant của phiên hiện tại.
2. **Vai trò kết nối (Role) không được là Owner hay Superuser:** chủ sở hữu bảng mặc định bỏ qua RLS (trừ khi bật thêm `FORCE ROW LEVEL SECURITY`), còn `superuser` và role có thuộc tính `BYPASSRLS` **luôn bỏ qua RLS**. Do đó bắt buộc tách 2 role: migration chạy bằng role owner, còn ứng dụng kết nối bằng role riêng (`shopnow_app`) chỉ có quyền CRUD tối thiểu.
3. **Fail-closed khi quên đặt tenant:** `current_setting('app.tenant_id', true)` trả `NULL` khi biến chưa từng được đặt (hoặc chuỗi rỗng sau khi `RESET`). Phép so sánh `tenant_id = NULL` không khớp dòng nào → trả rỗng thay vì lộ toàn bộ bảng.
4. **Phạm vi biến phiên:** tham số thứ 3 của `set_config(..., false)` giữ giá trị suốt phiên kết nối (phải `RESET` khi trả về pool); đặt `true` tương đương `SET LOCAL` chỉ sống trong transaction hiện tại. Về hiệu năng, chi phí RLS rất nhỏ nếu policy đơn giản và mọi index đều bắt đầu bằng cột `tenant_id`.

### 2.3 Rò rỉ Tenant ngoài Database: Thread pool, Async, Kafka và Cache

RLS bảo vệ tầng PostgreSQL, nhưng **không bảo vệ** RAM ứng dụng, Redis cache hay message broker. Khi `ThreadLocal` không được dọn hoặc key cache thiếu mã tenant, dữ liệu sẽ rò rỉ im lặng mà không ném bất kỳ exception nào:

```flow
title: Kịch bản rò rỉ chéo qua Cache thiếu tenant và ThreadLocal bẩn
actors: Tenant A, App Thread #1, Cache / DB, Tenant B
Tenant A -> App Thread #1: GET /settings (tenant=t_A) | Đặt ThreadLocal = t_A.
App Thread #1 -> Cache / DB: @Cacheable("store-settings") key=EMPTY -> lưu logo t_A | Method 0 tham số nên key rỗng!
App Thread #1 -x Tenant A: lỗi bất ngờ (quên finally clear) | Thread #1 trả về pool vẫn dính t_A!
Tenant B -> App Thread #1: GET /settings (tenant=t_B) | Tomcat cấp lại đúng Thread #1.
App Thread #1 -> Cache / DB: đọc cache "store-settings" key=EMPTY -> HIT!
Cache / DB --> Tenant B: trả về logo & số điện thoại của Tenant A! | RLS không thể cứu vì không chạm DB.
note: Phòng thủ: mọi đường đi dùng TenantContext.runAs() + tenantKeyGenerator bắt buộc có tenant
```

Sáu đường đi dễ mất hoặc dính tenant nhất cần kiểm soát đồng bộ:

| Đường đi dữ liệu | Vì sao rò / mất tenant | Biện pháp bắt buộc |
|---|---|---|
| `@Async`, `CompletableFuture`, executor | Chạy trên worker thread khác | Đăng ký `TaskDecorator` sao chép `TenantContext` + MDC và dọn trong `finally` |
| Virtual Thread (Java 21) | Không tự kế thừa `ThreadLocal` thường | Truyền tường minh qua wrapper `runAs` (hoặc `ScopedValue`) |
| Kafka consumer | Không có HTTP request | Producer gắn header `X-Tenant-Id`; consumer kiểm tra hợp lệ rồi bọc `runAs` |
| `@Scheduled` / Batch job | Chạy nền không có request | Lặp danh sách tenant đang hoạt động, đặt `runAs(tenantId, ...)` từng vòng |
| `@Cacheable` (Caffeine / Redis) | Key mặc định không chứa tenant | Đặt `tenantKeyGenerator` làm mặc định qua `CachingConfigurer` |
| Gọi microservice nội bộ | Service đích không biết tenant | Truyền qua JWT đã ký hoặc header nội bộ có xác thực dịch vụ |

## 3. Triển khai thực tế và kiểm thử

Mục này cài đặt mô hình lai hoàn chỉnh cho ShopNow Commerce Cloud trên **Spring Boot 3 + Hibernate 6 + PostgreSQL 16**.

### 3.1 `TenantContext` tự dọn và `TenantFilter` kiểm tra thành viên

Khoá chặt phương thức `set`/`clear` ở phạm vi package để lập trình viên không thể tuỳ ý set `ThreadLocal` mà quên dọn; mọi code nghiệp vụ đều đi qua `runAs(...)` và `require()`:

```java
public final class TenantContext {
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();
    private TenantContext() {}

    public static Optional<String> current() { return Optional.ofNullable(CURRENT.get()); }

    public static String require() {
        String t = CURRENT.get();
        if (t == null) {
            throw new IllegalStateException("Không có tenant trong ngữ cảnh hiện tại");
        }
        return t;
    }

    public static void runAs(String tenantId, Runnable work) {
        String previous = CURRENT.get();
        CURRENT.set(tenantId);
        try {
            work.run();
        } finally {
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
        }
    }

    static void set(String tenantId) { CURRENT.set(tenantId); }
    static void clear() { CURRENT.remove(); }
}
```

Filter xác định tenant từ **claim trong JWT đã được Spring Security xác thực** (nếu dùng subdomain cho giao diện, vẫn phải đối chiếu quyền thành viên vì user của tenant A hoàn toàn gõ được subdomain của tenant B), đặt ngay sau filter xác thực JWT:

```java
@Component
class TenantFilter extends OncePerRequestFilter {
    private final TenantMembership membership;

    TenantFilter(TenantMembership membership) { this.membership = membership; }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwt) {
            String tenant = jwt.getToken().getClaimAsString("tenant");
            if (tenant == null || !membership.isMember(jwt.getName(), tenant)) {
                res.sendError(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
            TenantContext.set(tenant);
            MDC.put("tenant", tenant);
        }
        try {
            chain.doFilter(req, res);
        } finally {
            TenantContext.clear();
            MDC.remove("tenant");
        }
    }
}
```

Các endpoint công khai hoặc health check đi qua mà không đặt tenant; nếu vô tình chạm dữ liệu thuộc tenant, cả `require()` lẫn RLS sẽ fail-closed.

### 3.2 Lớp 1 (`@TenantId`) và Lớp 2 (PostgreSQL RLS + `MultiTenantConnectionProvider`)

Trên entity, mọi ràng buộc duy nhất và index đều phải đặt **`tenant_id` đứng đầu** (nếu chỉ đặt `unique(code)`, cửa hàng B không tạo được đơn `ORD-1001` đã có ở cửa hàng A, đồng thời lỗi trùng còn tiết lộ sự tồn tại dữ liệu của tenant khác):

```java
@Entity
@Table(name = "orders",
       uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "code"}),
       indexes = @Index(columnList = "tenant_id, created_at"))
public class Order {
    @Id @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;

    @TenantId // Hibernate 6 tự lọc khi đọc và tự gán khi persist
    @Column(name = "tenant_id", nullable = false, updatable = false)
    private String tenantId;

    private String code;
}

@Component
class TenantResolver implements CurrentTenantIdentifierResolver<String>, HibernatePropertiesCustomizer {
    static final String NO_TENANT = "__none__"; // fail-closed: không khớp bất kỳ tenant nào

    @Override public String resolveCurrentTenantIdentifier() { return TenantContext.current().orElse(NO_TENANT); }
    @Override public boolean validateExistingCurrentSessions() { return true; }
    @Override public void customize(Map<String, Object> props) {
        props.put(AvailableSettings.MULTI_TENANT_IDENTIFIER_RESOLVER, this);
    }
}
```

Migration PostgreSQL bật đủ `ENABLE` + `FORCE ROW LEVEL SECURITY` và cấp quyền cho role ứng dụng `shopnow_app` (không phải owner, không `BYPASSRLS`):

```sql
ALTER TABLE orders ENABLE ROW LEVEL SECURITY;
ALTER TABLE orders FORCE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation ON orders
  USING (tenant_id = current_setting('app.tenant_id', true))
  WITH CHECK (tenant_id = current_setting('app.tenant_id', true));

GRANT SELECT, INSERT, UPDATE, DELETE ON orders TO shopnow_app;
```

Kết nối Hibernate với PostgreSQL RLS (và đồng thời mở rộng định tuyến database riêng cho khách doanh nghiệp qua `TenantDataSources`):

```java
@Component
class HybridConnectionProvider implements MultiTenantConnectionProvider<String>, HibernatePropertiesCustomizer {
    private final TenantDataSources dataSources;

    HybridConnectionProvider(TenantDataSources dataSources) { this.dataSources = dataSources; }

    @Override
    public Connection getConnection(String tenantId) throws SQLException {
        Connection c = dataSources.forTenant(tenantId).getConnection();
        try (PreparedStatement ps = c.prepareStatement("SELECT set_config('app.tenant_id', ?, false)")) {
            ps.setString(1, tenantId);
            ps.execute();
        } catch (SQLException e) { c.close(); throw e; }
        return c;
    }

    @Override
    public void releaseConnection(String tenantId, Connection c) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute("RESET app.tenant_id"); // BẮT BUỘC dọn trước khi trả kết nối về HikariCP
        } finally { c.close(); }
    }

    @Override public Connection getAnyConnection() throws SQLException { return dataSources.shared().getConnection(); }
    @Override public void releaseAnyConnection(Connection c) throws SQLException { c.close(); }
    @Override public boolean supportsAggressiveRelease() { return false; }
    @Override public boolean isUnwrappableAs(Class<?> t) { return false; }
    @Override public <T> T unwrap(Class<T> t) { throw new UnsupportedOperationException(); }
    @Override public void customize(Map<String, Object> props) {
        props.put(AvailableSettings.MULTI_TENANT_CONNECTION_PROVIDER, this);
    }
}
```

Định tuyến mô hình lai trong `TenantDataSources` (mật khẩu từng DB lấy từ Secret Manager; tính trước tổng kết nối `20 DB × 10 pool × số pod` và chạy Flyway cho mọi database):

```java
@Component
class TenantDataSources {
    private final DataSource sharedPool;
    private final Map<String, DataSource> dedicated = new ConcurrentHashMap<>();
    private final TenantDirectory directory;

    TenantDataSources(DataSource sharedPool, TenantDirectory directory) {
        this.sharedPool = sharedPool;
        this.directory = directory;
    }

    DataSource shared() { return sharedPool; }

    DataSource forTenant(String tenantId) {
        TenantInfo info = directory.get(tenantId);
        if (!info.dedicated()) return sharedPool;
        return dedicated.computeIfAbsent(tenantId, id -> {
            HikariConfig cfg = new HikariConfig();
            cfg.setJdbcUrl(info.jdbcUrl());
            cfg.setUsername(info.username());
            cfg.setPassword(info.password()); // lấy từ Secret Manager
            cfg.setMaximumPoolSize(10);
            cfg.setPoolName("tenant-" + id);
            return new HikariDataSource(cfg);
        });
    }
}
```

Lưu ý quan trọng: `JdbcClient` và `JdbcTemplate` dùng thẳng `DataSource`, **không đi qua `MultiTenantConnectionProvider`** của Hibernate. Nếu codebase có dùng JDBC trực tiếp, bạn phải bọc chính `DataSource` bằng proxy đặt `set_config` / `RESET` tương tự.

### 3.3 Lan truyền sang Async, Job nền và khoá Cache mặc định

Ba mảnh ghép bịt kín các điểm rò rỉ ngoài tầng database:

```java
@Bean
TaskDecorator tenantPropagation() {
    return task -> {
        String tenant = TenantContext.current().orElse(null);
        Map<String, String> mdc = MDC.getCopyOfContextMap();
        return () -> {
            if (mdc != null) MDC.setContextMap(mdc);
            try {
                if (tenant == null) task.run();
                else TenantContext.runAs(tenant, task);
            } finally { MDC.clear(); }
        };
    };
}

@Scheduled(cron = "0 0 9 * * *")
void remindAbandonedCarts() {
    for (String tenantId : tenantDirectory.activeTenantIds()) {
        try {
            TenantContext.runAs(tenantId, () -> cartReminderService.remindAll());
        } catch (RuntimeException e) {
            log.error("Nhắc giỏ hàng lỗi, tenant={}", tenantId, e); // cô lập lỗi từng tenant
        }
    }
}
```

Đặt `KeyGenerator` có tiền tố `TenantContext.require()` làm mặc định qua `CachingConfigurer` để không bao giờ xảy ra lỗi quên key tenant trên `@Cacheable` (chỉ các cache dữ liệu công khai toàn hệ thống như tỉnh thành mới khai báo key generator riêng tường minh):

```java
@Configuration
@EnableCaching
class TenantCacheConfig implements CachingConfigurer {
    @Override
    public KeyGenerator keyGenerator() {
        return (target, method, params) ->
                TenantContext.require() + ":" + method.getName() + ":" + Arrays.deepToString(params);
    }
}
```

### 3.4 Test cách ly bắt buộc trên PostgreSQL thật

Cách ly tenant phải được chứng minh tự động trong CI bằng PostgreSQL thật (kết nối bằng role `shopnow_app` không phải owner để kiểm chứng thực sự cả lớp RLS lẫn native SQL):

```java
@SpringBootTest
@Testcontainers
class TenantIsolationIT {
    @Container @ServiceConnection
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")
            .withInitScript("init-rls-app-role.sql"); // tạo role shopnow_app không phải owner

    @Autowired OrderService orders;
    @Autowired OrderRepository repo;

    @Test
    void tenantCannotReadOrModifyAnotherTenantEvenViaNativeSql() {
        Long idOfA = callAs("t_A", () -> orders.create("ORD-1001").getId());

        callAs("t_B", () -> {
            assertThat(repo.findById(idOfA)).isEmpty();       // lớp Hibernate / RLS chặn
            assertThat(repo.countAllNative()).isZero();       // lớp RLS chặn native SQL
            assertThatThrownBy(() -> orders.cancel(idOfA))
                    .isInstanceOf(OrderNotFoundException.class); // trả 404, KHÔNG trả 403
            return null;
        });
    }

    private <T> T callAs(String tenant, Supplier<T> work) {
        AtomicReference<T> out = new AtomicReference<>();
        TenantContext.runAs(tenant, () -> out.set(work.get()));
        return out.get();
    }
}
```

Chú ý: khi tenant B truy cập ID thuộc tenant A, luôn trả **404 Not Found** thay vì 403 Forbidden để không tiết lộ ID đó có tồn tại trong hệ thống.

## 4. Bẫy thường gặp và sự cố

### 4.1 `TenantContext` không được dọn khiến thread pool mang tenant cũ

- **Triệu chứng:** rò rỉ dữ liệu chập chờn dưới tải cao (cửa hàng A thấy đơn cửa hàng B hoặc đơn mới ghi sang nhầm cửa hàng); chạy test đơn lẻ không tái hiện được.
- **Nguyên nhân:** set `ThreadLocal` không có `finally` clear; `TaskDecorator` chép tenant sang worker thread nhưng quên xoá; hoặc exception cắt ngang luồng trước khi dọn.
- **Cách phát hiện:** so sánh `tenant` trong MDC với `tenant_id` của bản ghi trả về; viết test đồng thời nhiều tenant xen kẽ trên một thread pool cố định nhỏ (2–4 thread).
- **Cách sửa:** chỉ cấp quyền đổi context qua `TenantContext.runAs(...)` và filter có `finally`; bật RLS `WITH CHECK` làm lớp chặn ghi nhầm tenant.

:::pitfall Một lớp phòng thủ là không đủ
`@TenantId` bỏ lọt native SQL; RLS không bảo vệ cache/Redis/S3; kiểm tra bằng tay trong code phụ thuộc trí nhớ lập trình viên. Cách ly tenant đạt chuẩn production bắt buộc có ≥ 2 lớp độc lập ở tầng dữ liệu cộng bộ test cách ly tự động chạy trong CI.
:::

### 4.2 Truy cập dữ liệu đi vòng qua lớp lọc (Native SQL, `JdbcTemplate`, role owner)

- **Triệu chứng:** màn hình báo cáo viết bằng `@Query(nativeQuery = true)` hoặc `JdbcTemplate` hiển thị dữ liệu cộng dồn của mọi khách hàng.
- **Nguyên nhân:** ba lỗi chồng nhau — `@TenantId` không lọc native SQL; `JdbcTemplate` mượn thẳng kết nối từ `DataSource` bỏ qua `MultiTenantConnectionProvider`; và ứng dụng lỡ kết nối PostgreSQL bằng role owner (bỏ qua RLS).
- **Cách phát hiện:** chạy test cách ly qua mọi repository/report service; rà soát role kết nối PostgreSQL trong production (`SELECT current_user, rolbypassrls FROM pg_roles`).
- **Cách sửa:** kết nối bằng role riêng không phải owner, bật `FORCE ROW LEVEL SECURITY`, bọc `DataSource` chung để cả `JdbcClient`/`JdbcTemplate` cũng được đặt `app.tenant_id`, và áp quy tắc review bắt buộc cho native query.

### 4.3 Ràng buộc duy nhất và index thiếu `tenant_id` đứng đầu

- **Triệu chứng:** khách hàng mới tạo sản phẩm bị báo lỗi *"SKU đã tồn tại"* dù cửa hàng trống trơn; hoặc truy vấn lọc theo ngày của cửa hàng nhỏ (100 đơn) chậm ngang khách doanh nghiệp (5 triệu đơn).
- **Nguyên nhân:** đặt `UNIQUE(sku)` thay vì `UNIQUE(tenant_id, sku)` và tạo index `(created_at)` không có `tenant_id` đứng đầu nên PostgreSQL phải quét dữ liệu của toàn bộ các tenant khác.
- **Cách phát hiện:** chạy `EXPLAIN ANALYZE` cho truy vấn của tenant nhỏ; viết script kiểm tra schema trong CI tìm mọi unique constraint/index trên bảng tenant mà thiếu cột đầu tiên là `tenant_id`.
- **Cách sửa:** đặt `tenant_id` làm cột dẫn đầu cho mọi unique constraint và B-tree index trên bảng dùng chung.

### 4.4 Noisy neighbor: khách lớn bóp nghẹt hàng nghìn khách nhỏ

- **Triệu chứng:** cứ 20 giờ tối toàn bộ 3.000 cửa hàng nhỏ cùng chậm hoặc timeout, trùng đúng lịch một khách doanh nghiệp chạy xuất báo cáo cuối ngày.
- **Nguyên nhân:** tài nguyên dùng chung (thread Tomcat, HikariCP pool, CPU/I/O PostgreSQL) không đặt hạn mức theo tenant.
- **Cách phát hiện:** gắn mã tenant vào `application_name` hoặc SQL comment để soi trên `pg_stat_activity` và slow query log; đo lượng request và độ trễ theo gói dịch vụ / top tenant.
- **Cách sửa:** giới hạn rate limit theo tenant tại Gateway, đưa báo cáo nặng vào hàng đợi giới hạn tối đa N job song song/tenant, đặt `statement_timeout`, và chuyển các tenant lớn sang database riêng (mô hình lai).

### 4.5 Migration chậm và lệch phiên bản khi có nhiều schema/database

- **Triệu chứng:** mỗi lần deploy Flyway chạy tuần tự qua 400 schema mất hàng giờ; lỗi ở schema thứ 180 để hệ thống kẹt trong trạng thái nửa cũ nửa mới.
- **Nguyên nhân:** số lượt migration nhân tuyến tính theo số schema hoặc số database riêng.
- **Cách phát hiện:** đo thời gian bước migration trong pipeline và truy vấn bảng `flyway_schema_history` đối chiếu phiên bản giữa các tenant.
- **Cách sửa:** áp dụng migration tương thích ngược (**expand/contract**) để code mới chạy được với cả schema cũ lẫn mới; chạy migration song song có giới hạn luồng; giữ số lượng silo ít bằng cách để đa số khách hàng nằm ở bảng chung.

## 5. Trade-off, so sánh và khi nào không dùng

| Tiêu chí | Database riêng (Silo) | Schema riêng (Bridge) | Bảng chung + RLS (Pool) |
|---|---|---|---|
| Rủi ro rò rỉ do lỗi code | Rất thấp | Thấp (rủi ro quên đổi schema) | Trung bình — giảm mạnh nhờ `@TenantId` + RLS |
| Sao lưu / khôi phục 1 tenant | Dễ (độc lập) | Trung bình (`pg_dump -n`) | Khó (phải lọc theo `tenant_id`) |
| Xoá sạch dữ liệu 1 tenant | `DROP DATABASE` | `DROP SCHEMA` | `DELETE` trên mọi bảng (dễ sót) |
| Độ phức tạp migration | Nhân theo số tenant | Nhân theo số tenant | 1 lần duy nhất |
| Connection pool | Pool riêng mỗi tenant (tốn kết nối) | Pool chung | Pool chung |
| Cách ly Noisy neighbor | Tốt nhất | Chung CPU & I/O DB | Chung toàn bộ |
| Báo cáo xuyên tenant | Khó | Trung bình | Dễ |
| Quy mô phù hợp | Vài chục tenant lớn | Vài chục – vài trăm | Hàng nghìn trở lên |

So sánh nguồn xác định tenant:

| Nguồn xác định | Ưu điểm | Rủi ro & Cách kiểm soát |
|---|---|---|
| **Claim trong JWT đã ký** | Đáng tin nhất, gắn chặt danh tính user | Đổi tenant phải cấp lại token |
| **Subdomain** (`shop.app.vn`) | Trải nghiệm UX tốt | **Bắt buộc** kiểm tra user thuộc tenant đó |
| **Header `X-Tenant-Id`** | Đơn giản | Client giả mạo được; chỉ dùng nội bộ giữa service đã xác thực |

**Khi nào KHÔNG cần xây multi-tenancy trong code:**
- **Chỉ có ít khách hàng doanh nghiệp sẵn sàng trả phí hạ tầng riêng:** tự động hoá triển khai mỗi khách một cụm single-tenant độc lập (Terraform/Helm) giúp codebase đơn giản hơn rất nhiều.
- **Dữ liệu tham chiếu công khai** (danh mục tỉnh thành, tỉ giá, bảng mã ngân hàng): không thuộc sở hữu tenant nào nên không gắn cột `tenant_id`.

Cây quyết định nhanh:

```text
Hợp đồng bắt buộc tách vật lý (DB riêng, khoá mã hoá riêng)?
├─ Có -> Database riêng (Silo) cho nhóm khách đó
└─ Không -> Quy mô số lượng tenant?
            ├─ Hàng nghìn tenant nhỏ     -> Bảng chung + @TenantId + RLS
            ├─ Vài chục – vài trăm       -> Schema riêng (Bridge)
            └─ Vừa nhiều nhỏ vừa có lớn  -> Mô hình lai (Pool + Silo)
Mọi mô hình: >= 2 lớp phòng thủ, test cách ly CI, tenant ở cache/log/async
```

## 6. Vận hành production

### 6.1 Quan sát theo tenant mà không làm nổ cardinality metric

- **Log:** luôn đặt `tenant` vào MDC và xuất log JSON để truy vết mọi hành động theo từng cửa hàng.
- **Metric (tránh cardinality explosion):** tuyệt đối không gắn tag `tenant_id` lên toàn bộ metric Prometheus khi có 3.000+ tenant — số chuỗi thời gian nhân lên hàng trăm nghìn sẽ đánh sập hệ thống metric. Chỉ gắn tag theo **gói dịch vụ (`tier=standard|enterprise`)** và riêng cho **top N tenant lớn nhất**; chi tiết của các tenant nhỏ tra cứu từ log hoặc bảng thống kê riêng.
- **PostgreSQL:** gắn mã tenant vào `application_name` hoặc SQL comment để `pg_stat_activity` và slow query log chỉ mặt điểm tên ngay tenant gây tải.

### 6.2 Giới hạn tài nguyên và Vòng đời Tenant

| Tài nguyên | Cơ chế giới hạn | Ngưỡng minh hoạ |
|---|---|---|
| Request API | Rate limit theo tenant ở API Gateway | 50 req/s gói thường |
| Tác vụ nặng (xuất báo cáo) | Hàng đợi giới hạn đồng thời theo tenant | Tối đa 2 job song song |
| Truy vấn DB | `statement_timeout` theo role / loại tác vụ | 5 s cho API, 5 phút cho báo cáo |
| Dung lượng lưu trữ | Quota lưu trữ S3 / DB theo gói | Theo hợp đồng |

**Chuyển một tenant từ bảng chung (Pool) lên database riêng (Silo) không mất dữ liệu:**
1. Khởi tạo database mới, chạy đầy đủ Flyway migration và kiểm tra kết nối.
2. Bật chế độ chỉ đọc (hoặc cửa sổ bảo trì ngắn) cho riêng tenant đó.
3. Sao chép toàn bộ dữ liệu lọc theo `tenant_id` sang database mới và đối soát số lượng bản ghi / checksum.
4. Cập nhật bản ghi định tuyến trong `TenantDirectory` (kèm làm mới cache định tuyến) và mở lại quyền ghi; sau khi ổn định mới dọn dữ liệu cũ ở bảng chung.

**Case study rò rỉ dữ liệu qua cache (kịch bản minh hoạ):** sau khi thêm `@Cacheable("store-settings")` cho method `settings()` không tham số, một số chủ cửa hàng bỗng nhìn thấy logo và số điện thoại của cửa hàng khác trong vài phút. Nguyên nhân: dù PostgreSQL đã bật RLS đầy đủ, cache nằm ngoài DB và `SimpleKeyGenerator` sinh `SimpleKey.EMPTY` dùng chung cho mọi tenant. Ứng phó: tắt cache bằng feature flag trong 10 phút, flush toàn bộ Redis, lọc danh sách tenant bị ảnh hưởng từ log truy cập (nhờ MDC `tenant`) để thông báo đúng quy trình sự cố bảo mật. Khắc phục triệt để: cài đặt `tenantKeyGenerator` làm mặc định với `TenantContext.require()` và bổ sung test cách ly hai tenant gọi cùng endpoint có cache.

## 7. Checklist cách ly và Review PR

- **Mọi bảng dữ liệu tenant đã bật `ENABLE` + `FORCE ROW LEVEL SECURITY`, có đủ `USING` + `WITH CHECK` và kiểm tra role ứng dụng không phải owner/superuser chưa?**
- **Mọi unique constraint và index mới trên bảng dùng chung đã đặt `tenant_id` đứng đầu chưa?**
- **PR có thêm native SQL (`nativeQuery = true`) hoặc `JdbcClient`/`JdbcTemplate` không?** Nếu có, xác nhận kết nối đi qua wrapper đặt `app.tenant_id` và có test cách ly kèm theo.
- **PR có thêm `@Cacheable`, `@Async`, `@Scheduled` hay Kafka consumer không?** Đảm bảo dùng `tenantKeyGenerator`, `TaskDecorator` và `TenantContext.runAs(...)`.
- **Endpoint truy cập tài nguyên theo ID có trả 404 (không trả 403) khi ID thuộc tenant khác không?**
- **Có test cách ly tự động (`TenantIsolationIT`) chạy trên PostgreSQL thật với role ứng dụng cho mọi repository/endpoint mới chưa?**

## 8. Góc phỏng vấn

Multi-tenancy là câu hỏi thiết kế kinh điển cho vị trí Senior/Staff Backend: không có đáp án duy nhất, interviewer chấm điểm tư duy cân nhắc trade-off và độ sâu về bảo mật cách ly dữ liệu.

:::interview "Thiết kế multi-tenant cho một nền tảng SaaS: chọn database riêng, schema riêng hay bảng chung có cột `tenant_id`?"
Tôi luôn hỏi rõ yêu cầu trước khi chọn: số lượng tenant dự kiến, mức chênh lệch kích thước giữa các tenant, yêu cầu tuân thủ (tách vật lý, khoá mã hoá riêng, xoá/backup riêng) và nhu cầu báo cáo xuyên tenant.

- **Database riêng (Silo):** cách ly mạnh nhất, backup/xoá bằng `DROP DATABASE`, tránh noisy neighbor tốt; nhưng connection pool và migration nhân theo số tenant nên chỉ hợp vài chục tenant lớn.
- **Schema riêng (Bridge):** tách namespace trên cùng DB; bắt đầu nặng nề khi lên hàng trăm schema vì migration lặp lại.
- **Bảng chung + `tenant_id` (Pool):** rẻ nhất, 1 lần migration, gánh được hàng nghìn tenant nhỏ; đánh đổi là cách ly dựa vào phần mềm nên bắt buộc triển khai phòng thủ hai lớp (`@TenantId` + PostgreSQL RLS) và đặt `tenant_id` đầu mọi index/unique constraint.
- **Đề xuất thực tế cho B2B nhiều gói:** **mô hình lai** — bảng chung cho khách nhỏ, database riêng cho khách doanh nghiệp, chạy chung 1 codebase nhờ `MultiTenantConnectionProvider` định tuyến theo `TenantDirectory`.

**Follow-up hay gặp:**
- *"Làm sao chuyển một khách hàng đang ở bảng chung sang database riêng khi họ nâng cấp lên gói Enterprise?"* → Tạo DB mới và chạy đủ migration → chuyển riêng tenant đó sang chế độ chỉ đọc trong cửa sổ ngắn → copy toàn bộ bảng lọc theo `tenant_id` và đối soát số lượng/checksum → cập nhật định tuyến trong `TenantDirectory` (xoá cache định tuyến) rồi mở lại ghi → giữ dữ liệu cũ một thời gian dự phòng trước khi dọn.
- *"Vì sao đặt `UNIQUE(code)` là sai trên bảng chung?"* → Hai cửa hàng hoàn toàn có thể cùng sinh mã đơn `ORD-1001` hay cùng mã SKU; `UNIQUE(code)` vừa chặn sai nghiệp vụ vừa làm lộ thông tin mã đó đã tồn tại ở tenant khác. Bắt buộc đặt `UNIQUE(tenant_id, code)`.

**Bị trừ điểm:** chọn cứng một mô hình mà không hỏi yêu cầu, hoặc nói "cứ thêm `WHERE tenant_id = ?` vào các câu query là đủ".
:::

:::interview "Làm sao đảm bảo tenant A không bao giờ đọc hoặc ghi nhầm vào dữ liệu của tenant B trong Spring Boot?"
Áp dụng **phòng thủ nhiều lớp độc lập (defense in depth)** với nguyên tắc **fail-closed**:

1. **Xác thực & ngữ cảnh:** lấy tenant từ claim trong JWT đã ký (nếu dùng subdomain phải đối chiếu quyền thành viên), đặt vào `TenantContext` + MDC, bắt buộc xoá trong `finally` và chỉ cho đổi qua `runAs()`.
2. **Tầng dữ liệu lớp 1 (ORM):** `@TenantId` của Hibernate 6 tự lọc khi đọc và tự gán khi `persist`; resolver trả giá trị `__none__` khi thiếu tenant.
3. **Tầng dữ liệu lớp 2 (PostgreSQL RLS):** bật `ENABLE` + `FORCE ROW LEVEL SECURITY` với cả `USING` lẫn `WITH CHECK` theo `current_setting('app.tenant_id', true)` (fail-closed trả 0 dòng khi chưa đặt). `MultiTenantConnectionProvider` (và wrapper `DataSource` cho JDBC) gọi `set_config` khi mượn kết nối và `RESET` khi trả về pool.
4. **Ngoài database:** `TaskDecorator` cho `@Async`, header được kiểm tra + `runAs` cho Kafka, lặp từng tenant cho `@Scheduled`, và `KeyGenerator` mặc định có `TenantContext.require()` cho `@Cacheable`.
5. **Không rò siêu dữ liệu & kiểm chứng:** trả `404` thay vì `403`; bắt buộc có `TenantIsolationIT` chạy trên Testcontainers PostgreSQL với role ứng dụng thật.

**Follow-up hay gặp:**
- *"Vì sao role PostgreSQL mà ứng dụng dùng kết nối không được là owner của bảng?"* → Vì trong PostgreSQL, chủ sở hữu bảng mặc định bỏ qua RLS (và superuser / role có `BYPASSRLS` luôn bỏ qua RLS bất kể cấu hình). Phải tách riêng: migration chạy bằng role owner, còn ứng dụng kết nối bằng role riêng không có `BYPASSRLS` kết hợp `FORCE ROW LEVEL SECURITY`.
- *"Hệ thống đã có `@TenantId` và RLS đầy đủ nhưng khách hàng vẫn thấy dữ liệu của nhau — cache có thể là thủ phạm như thế nào?"* → Cache nằm ngoài database nên RLS không chặn được. Nếu gắn `@Cacheable("store-settings")` lên method không tham số mà quên gắn tenant vào key, `SimpleKeyGenerator` dùng chung `SimpleKey.EMPTY` cho mọi tenant, khiến tenant B đọc trúng dữ liệu tenant A đã lưu trước đó.

**Bị trừ điểm:** chỉ nhắc filter ở tầng controller, hoặc bỏ quên các đường rò rỉ qua cache, thread pool, `@Async` và job nền.
:::

## Key takeaways

- Chọn silo (DB riêng), bridge (schema) hay pool (bảng chung) theo quy mô và tuân thủ; mô hình lai (pool + silo) trên cùng codebase phù hợp nhất cho SaaS nhiều gói.
- Xác định tenant từ JWT đã ký kèm kiểm tra thành viên, cô lập qua `TenantContext.runAs()` và luôn dọn trong `finally` với hành vi fail-closed.
- Tầng dữ liệu bảng chung bắt buộc có 2 lớp độc lập: `@TenantId` của Hibernate 6 và PostgreSQL RLS (`ENABLE` + `FORCE`, `USING` + `WITH CHECK`, role không phải owner).
- Luôn `RESET app.tenant_id` trong `releaseConnection()` của `MultiTenantConnectionProvider` và bọc cả `DataSource` nếu dùng `JdbcClient`/`JdbcTemplate`.
- Bịt kín rò rỉ ngoài DB: `TaskDecorator` cho async, `tenantKeyGenerator` mặc định cho cache, kiểm tra header cho Kafka, `tenant_id` đứng đầu mọi index/unique constraint.
- Chứng minh cách ly bằng test tự động trên PostgreSQL thật, trả 404 thay vì 403, và giới hạn tài nguyên theo tenant để chống noisy neighbor.
