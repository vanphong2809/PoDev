---
id: art-spring-multi-tenancy
slug: spring-multi-tenancy
title: "Multi-tenant SaaS với Spring Boot: tách dữ liệu theo tenant, Hibernate, RLS và rò rỉ"
summary: "Thiết kế multi-tenant cho SaaS trên Spring Boot: database, schema hay cột tenant_id; tenant context, @TenantId và MultiTenantConnectionProvider, Row-Level Security của PostgreSQL và cách chặn rò rỉ giữa tenant."
topic: spring
subtopic: "Data JPA"
level: expert
readTimeMin: 35
tags: [multi-tenancy, saas, hibernate, row-level-security, tenant-isolation, postgresql]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-47, q-spring-48]
relatedArticles: [spring-data-jpa-queries, spring-transactional, spring-concurrency-models, authorization-models]
---

Trong một sản phẩm SaaS, lỗi tệ nhất không phải là sập hệ thống, mà là khách hàng A nhìn thấy dữ liệu của khách hàng B.

Chỉ cần một lỗi nhỏ: một câu truy vấn quên điều kiện `tenant_id`, một khoá cache thiếu mã tenant, hay một thread trong pool còn giữ tenant của request trước. Mỗi lỗi như vậy đều đủ để thành một sự cố bảo mật phải báo cáo cho mọi khách hàng.

Bài này đi từ lựa chọn kiến trúc dữ liệu, tới cách cài đặt nhiều lớp phòng thủ trong Spring Boot, Hibernate và PostgreSQL, và cách vận hành khi số tenant tăng lên hàng nghìn.

## 1. Tổng quan: multi-tenancy là gì và tại sao khó

Mục này trả lời ba câu hỏi: multi-tenancy giải quyết bài toán kinh doanh gì, có những mô hình tách dữ liệu nào, và vì sao đây là bài toán của cả kiến trúc chứ không chỉ của một annotation.

### 1.1 Vấn đề cần giải quyết

ShopNow mở rộng thành **ShopNow Commerce Cloud**: một nền tảng cho người bán tự mở cửa hàng trực tuyến. Sau một năm, nền tảng có:

- khoảng 3.000 cửa hàng nhỏ, mỗi cửa hàng vài trăm đơn mỗi tháng;
- 20 khách hàng doanh nghiệp, mỗi khách hàng trăm nghìn đơn mỗi tháng, kèm yêu cầu riêng về lưu trữ dữ liệu.

Mọi cửa hàng dùng chung một bộ service. Đội phải trả lời cùng lúc bốn câu hỏi:

- **Chi phí:** lưu dữ liệu của 3.020 cửa hàng thế nào để chi phí hợp lý mà không bị lẫn lộn?
- **Cách ly:** làm sao bảo đảm mọi truy vấn, mọi job nền, mọi khoá cache chỉ chạm tới dữ liệu của đúng cửa hàng?
- **Ảnh hưởng lẫn nhau:** một khách doanh nghiệp chạy báo cáo nặng, thì 3.000 cửa hàng nhỏ có bị chậm theo không?
- **Yêu cầu riêng:** khách doanh nghiệp muốn dữ liệu nằm trong database riêng, sao lưu và xoá được riêng. Có làm được không, mà không phải duy trì hai bộ code?

### 1.2 Multi-tenancy là gì

**Multi-tenancy** là kiến trúc trong đó **một bộ phần mềm** phục vụ **nhiều khách hàng độc lập**. Mỗi khách hàng được gọi là một **tenant**. Mỗi tenant chỉ thấy dữ liệu và cấu hình của mình, như thể họ đang dùng một hệ thống riêng.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới một toà chung cư. Mọi căn hộ dùng chung móng, thang máy, đường điện (tức hạ tầng và code). Nhưng mỗi hộ có cửa và chìa khoá riêng (tức cách ly dữ liệu).

Có ba cách "xây nhà":

- **Mỗi hộ một căn nhà riêng biệt:** database riêng.
- **Một toà nhà chia thành các căn hộ:** schema riêng.
- **Một sảnh lớn chia bằng vách ngăn và bảng tên:** cột `tenant_id` trong bảng dùng chung.

Càng dùng chung nhiều thì càng rẻ, nhưng chỉ một vách ngăn hỏng là lộ cả hai bên. Phép so sánh đúng ở điểm cốt lõi: mức cách ly và chi phí tỉ lệ nghịch với nhau.

```text
 Database riêng (silo)     Schema riêng (bridge)      Bảng chung (pool)
 ┌────────┐ ┌────────┐     ┌──────────────────┐      ┌──────────────────────┐
 │ db_t1  │ │ db_t2  │     │ db               │      │ db                   │
 │ orders │ │ orders │     │ ├ t1.orders      │      │ orders               │
 └────────┘ └────────┘     │ └ t2.orders      │      │  tenant_id | id | ...│
                           └──────────────────┘      │  t1        | 1  |    │
                                                     │  t2        | 1  |    │
                                                     └──────────────────────┘
 cách ly cao, đắt      ───────────────────────────>   rẻ, cách ly dựa vào code
```

### 1.3 Dùng để làm gì

- **Nền tảng SaaS cho doanh nghiệp:** quản lý bán hàng, CRM, kế toán, nhân sự. Mỗi công ty là một tenant.
- **Marketplace và nền tảng thương mại** cho người bán tự vận hành cửa hàng.
- **Nền tảng nội bộ dùng chung** cho nhiều đơn vị, công ty con trong một tập đoàn.
- **Sản phẩm B2B có nhiều gói dịch vụ:** gói thường dùng chung hạ tầng, gói doanh nghiệp có hạ tầng riêng.

Các sản phẩm SaaS lớn như Salesforce được biết đến với mô hình dữ liệu dùng chung ở quy mô rất lớn. Nhiều nhà cung cấp khác chọn mô hình lai: tách khách hàng lớn ra hạ tầng riêng.

### 1.4 Vì sao chọn mô hình nào (và khi nào không cần multi-tenancy)

| Mô hình | Cách ly | Chi phí mỗi tenant | Vận hành | Hợp khi |
|---|---|---|---|---|
| **Database riêng** | Cao nhất: sao lưu, khôi phục, xoá riêng | Cao | Nặng: migration, pool kết nối, giám sát nhân theo số tenant | Ít tenant lớn, yêu cầu tuân thủ nghiêm |
| **Schema riêng** | Trung bình: cùng database, khác namespace | Trung bình | Migration lặp cho mỗi schema; nghìn schema là khó | Vài chục tới vài trăm tenant |
| **Bảng chung + `tenant_id`** | Phụ thuộc code và database (RLS) | Thấp nhất | Một schema, một migration | Hàng nghìn tenant nhỏ |
| **Lai** | Theo từng nhóm khách | Theo gói | Phải hỗ trợ hai cơ chế | Có cả khách nhỏ lẫn khách doanh nghiệp |

**Khi nào không cần multi-tenancy trong code:**

- **Số khách hàng ít, và mỗi khách sẵn sàng trả tiền cho hệ thống riêng.** Hãy triển khai một bản riêng cho mỗi khách (single-tenant), và tự động hoá việc triển khai, thay vì làm code phức tạp thêm.
- **Dữ liệu không thuộc về khách nào**, như catalog sản phẩm công khai hay tỉ giá. Loại dữ liệu này không cần cột `tenant_id`.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Truy vấn với Spring Data JPA](spring-data-jpa-queries), [`@Transactional` từ A–Z](spring-transactional), [Mô hình đồng thời trong Spring](spring-concurrency-models). Bài dùng Spring Boot 3.x, Hibernate 6.x và PostgreSQL.

- **Mục 2**: thuật ngữ: tenant context, resolver, silo/bridge/pool, RLS, noisy neighbor.
- **Mục 3**: vòng đời tenant trong một request; Hibernate xử lý multi-tenancy thế nào; RLS làm lớp phòng thủ thứ hai; tenant context đi qua thread, job, message ra sao.
- **Mục 4**: cài đặt mô hình lai cho ShopNow Commerce Cloud: bảng chung với `@TenantId` và RLS, database riêng cho khách doanh nghiệp, async, cache, test cách ly.
- **Mục 5–7**: các bẫy, trade-off, vận hành và case study rò rỉ dữ liệu.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn được mô hình phù hợp và cài đặt được ít nhất hai lớp phòng thủ độc lập để một lỗi code không làm lộ dữ liệu giữa tenant.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Tenant** | Một khách hàng độc lập của nền tảng, sở hữu dữ liệu riêng | Cửa hàng `minh-anh-shop` |
| **Tenant context** | Mã tenant của luồng xử lý hiện tại, đặt một lần, dùng ở mọi tầng | `TenantContext.current()` |
| **Tenant resolution** | Xác định tenant từ request: subdomain, claim trong JWT, header | `minh-anh.shopnow.app` → `t_102` |
| **Silo / bridge / pool** | Database riêng / schema riêng / bảng chung | Gói doanh nghiệp là silo |
| **Discriminator column** | Cột `tenant_id` phân biệt dữ liệu trong bảng chung | `orders.tenant_id` |
| **`@TenantId`** | Annotation của Hibernate 6 đánh dấu cột tenant: tự lọc khi đọc, tự gán khi ghi | `@TenantId String tenantId` |
| **`MultiTenantConnectionProvider`** | Điểm mở rộng của Hibernate trả kết nối theo tenant | Chọn database hoặc đặt biến phiên |
| **RLS** (Row-Level Security) | Tính năng PostgreSQL lọc dòng theo chính sách ở tầng database | `USING (tenant_id = current_setting('app.tenant_id'))` |
| **Noisy neighbor** | Một tenant dùng quá nhiều tài nguyên làm chậm tenant khác | Báo cáo nặng của khách lớn |
| **Defense in depth** | Nhiều lớp kiểm soát độc lập, một lớp hỏng thì lớp khác vẫn chặn | Code lọc + RLS |

**Mô hình tư duy:** mọi đường đi của dữ liệu đều phải mang theo tenant: request HTTP, truy vấn database, khoá cache, message Kafka, file trên S3, log, metric, job nền.

Với từng đường đi, hãy hỏi ba câu:

1. **Tenant được xác định ở đâu?**
2. **Ai bảo đảm nó được áp dụng?**
3. **Nếu quên, lớp nào chặn lại?**

Một thiết kế chỉ dựa vào việc "lập trình viên nhớ thêm `where tenant_id = ?`" là thiết kế chắc chắn sẽ rò rỉ.

## 3. Cơ chế hoạt động

Mục này đi qua bốn phần: tenant được xác định và lan qua từng tầng thế nào, Hibernate thực thi cách ly ra sao, PostgreSQL làm lớp phòng thủ thứ hai thế nào, và tenant context hay bị mất ở đâu.

### 3.1 Vòng đời tenant trong một request

```flow
title: Tenant đi qua một request
actors: Client, TenantFilter, Service, Database
Client -> TenantFilter: GET /orders (JWT có claim tenant=t_102)
TenantFilter -> TenantFilter: xác thực JWT, kiểm tra user thuộc t_102 | Không tin header tuỳ ý từ client
TenantFilter -> Service: TenantContext = t_102, MDC tenant=t_102
Service -> Database: Hibernate: where tenant_id = 't_102' (@TenantId) | Lớp 1: ORM tự lọc
Database -> Database: RLS kiểm tra app.tenant_id = 't_102' | Lớp 2: database tự lọc
Database --> Service: chỉ dòng của t_102
Service --> TenantFilter: response
TenantFilter -> TenantFilter: finally: xoá TenantContext, MDC
```

Các bước:

1. **Xác định tenant.** Nguồn đáng tin nhất là claim trong token đã được ký (JWT do hệ thống xác thực phát hành). Subdomain (`minh-anh.shopnow.app`) tiện cho giao diện, nhưng phải được đối chiếu với quyền của người dùng: người dùng của tenant A hoàn toàn có thể gõ subdomain của tenant B.
2. **Kiểm tra thành viên.** Người dùng có thuộc tenant đó không, với vai trò gì? Nhân viên hỗ trợ của nền tảng, người cần truy cập nhiều tenant, phải đi qua một cơ chế riêng có ghi audit.
3. **Đặt tenant context** vào một biến gắn với luồng xử lý (thường là `ThreadLocal`), và vào MDC để log có mã tenant.
4. **Áp dụng ở tầng dữ liệu:** ORM thêm điều kiện lọc, và database kiểm tra thêm một lần nữa.
5. **Dọn dẹp** trong `finally`, vì thread sẽ được tái sử dụng cho request khác.

### 3.2 Hibernate xử lý multi-tenancy thế nào

Hibernate 6 hỗ trợ hai nhóm cơ chế, có thể dùng kết hợp với nhau.

#### a) Bảng chung với `@TenantId`

Khi mở một `Session`, Hibernate gọi `CurrentTenantIdentifierResolver.resolveCurrentTenantIdentifier()` để biết tenant hiện tại. Sau đó, với mọi entity có field `@TenantId`:

- **Khi đọc:** truy vấn HQL/JPQL và Criteria (kể cả derived query của Spring Data) được tự thêm điều kiện `tenant_id = :tenant`.
- **Khi ghi:** lúc `persist`, field `@TenantId` được tự gán bằng tenant hiện tại.
- **Khi tải theo id** (`find`, `findById`): hành vi lọc phụ thuộc phiên bản Hibernate. Đừng giả định; hãy kiểm chứng bằng test cách ly (mục 4.7), và để RLS ở lớp dưới bảo đảm kết quả.

**Giới hạn quan trọng:**

- **Native SQL không được lọc tự động.**
- Bất cứ code nào đặt được tenant context khác (ví dụ một job nền chạy sai) vẫn đọc được dữ liệu của tenant đó.

Đây là lý do cần thêm lớp phòng thủ thứ hai.

#### b) Kết nối theo tenant với `MultiTenantConnectionProvider`

Khi `Session` cần kết nối, Hibernate gọi `getConnection(tenantId)` thay vì lấy kết nối chung. Khi xong, nó gọi `releaseConnection(tenantId, connection)`. Bạn quyết định làm gì trong hai method này, tuỳ mô hình:

- **Database riêng:** chọn `DataSource` của tenant, và lấy kết nối từ pool của nó.
- **Schema riêng:** lấy kết nối chung, rồi gọi `connection.setSchema("t_102")`. Khi trả kết nối, phải đặt lại schema.
- **Bảng chung:** lấy kết nối chung, rồi đặt biến phiên `app.tenant_id` để RLS dùng. Khi trả kết nối, phải xoá biến này.

**Hệ quả thực tế:** kết nối được trả về pool và dùng lại cho tenant khác. Vì vậy **bước dọn dẹp trong `releaseConnection` quan trọng ngang với bước thiết lập**. Quên xoá biến phiên hay schema nghĩa là lần dùng kết nối tiếp theo mang theo tenant cũ.

### 3.3 Row-Level Security: lớp phòng thủ ở database

**Row-Level Security** (RLS) của PostgreSQL cho phép gắn **chính sách** (policy) vào một bảng. Mỗi câu lệnh chỉ thấy, và chỉ sửa được, những dòng thoả điều kiện của chính sách, bất kể câu SQL được viết thế nào.

Ví dụ dưới cho thấy RLS cứu một câu truy vấn quên điều kiện tenant:

```text
 Ứng dụng đặt: select set_config('app.tenant_id', 't_102', false)
 Câu SQL:      select * from orders where status = 'PAID'      (quên tenant_id)
 PostgreSQL:   select * from orders where status = 'PAID'
                 AND tenant_id = current_setting('app.tenant_id', true)   <- policy
 Kết quả:      chỉ đơn của t_102
```

Bốn quy tắc cần nhớ:

**1. RLS chỉ có hiệu lực khi được bật đủ.** Bảng phải bật `ENABLE ROW LEVEL SECURITY`, và phải có policy.

**2. Một số role bỏ qua RLS.**

- Chủ sở hữu bảng (owner) mặc định bỏ qua RLS, trừ khi bật thêm `FORCE ROW LEVEL SECURITY`.
- Superuser và role có thuộc tính `BYPASSRLS` luôn bỏ qua RLS.

Vì vậy ứng dụng phải kết nối bằng một role riêng, **không** phải owner của bảng, và không phải superuser. Migration thì chạy bằng role owner.

**3. Quên đặt tenant thì không thấy gì.** `current_setting('app.tenant_id', true)` trả `NULL` khi biến chưa từng được đặt (và trả chuỗi rỗng nếu biến đã bị reset). So sánh với `NULL` hay chuỗi rỗng đều không khớp tenant nào. Kết quả là **không thấy dòng nào**, thay vì thấy tất cả. Đây là hành vi "đóng khi lỗi" (fail closed) mà ta mong muốn.

**4. Phạm vi của biến phiên.** `set_config(name, value, false)` giữ giá trị suốt phiên kết nối; với `true`, giá trị chỉ sống trong transaction hiện tại (tương đương `SET LOCAL`). Khi dùng connection pool, hoặc dùng mức transaction, hoặc phải dọn sạch khi trả kết nối.

**Chi phí của RLS:** policy được thêm vào mọi truy vấn như một điều kiện `WHERE`. Nếu index bắt đầu bằng `tenant_id`, chi phí thường nhỏ. Nhưng điều kiện phức tạp trong policy (gọi hàm, truy vấn con) có thể làm kế hoạch truy vấn xấu đi.

### 3.4 Tenant context hay bị mất ở đâu

`ThreadLocal` chỉ sống trên thread đã đặt nó. Mỗi khi công việc chuyển sang thread khác, hoặc bắt đầu từ một nơi không phải request HTTP, tenant context phải được truyền hoặc đặt lại một cách tường minh:

| Đường đi | Vì sao mất | Cách xử lý |
|---|---|---|
| `@Async`, `CompletableFuture`, executor | Chạy trên thread khác | `TaskDecorator` chép context và dọn sau khi chạy |
| Virtual thread tạo mới | Không thừa hưởng `ThreadLocal` của thread cha (trừ `InheritableThreadLocal`) | Truyền tường minh |
| Kafka consumer | Không có request HTTP | Đọc tenant từ header của message, kiểm tra hợp lệ, đặt context cho từng message |
| `@Scheduled`, job batch | Không có request; thường xử lý nhiều tenant | Lặp qua từng tenant, đặt context cho từng vòng |
| Cache (`@Cacheable`) | Khoá cache không chứa tenant | Khoá luôn có tiền tố tenant |
| Gọi service khác | Service kia không biết tenant | Truyền qua token hoặc header được ký |

Có một trường hợp còn nguy hiểm hơn "mất tenant": thread trong pool không được dọn, nên mang theo tenant của lần dùng trước.

Với `@TenantId` và RLS, điều đó nghĩa là công việc tiếp theo đọc, và **ghi**, dữ liệu vào nhầm tenant. Lỗi này khó phát hiện hơn nhiều so với lỗi "không có tenant", vì không có exception nào được ném ra.

## 4. Sử dụng trong thực tế

Mục này cài đặt mô hình lai cho ShopNow Commerce Cloud, với cùng một bộ code:

- cửa hàng nhỏ dùng bảng chung, có hai lớp phòng thủ;
- khách doanh nghiệp có database riêng.

### 4.1 TenantContext và filter xác định tenant

Đầu tiên là nơi lưu tenant của luồng hiện tại. Để ý hai method:

- `require()` ném lỗi khi thiếu tenant;
- `runAs(...)` tự dọn dẹp sau khi chạy xong, kể cả khi có exception.

```java
public final class TenantContext {
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();
    private TenantContext() {}

    public static Optional<String> current() { return Optional.ofNullable(CURRENT.get()); }

    public static String require() {
        String t = CURRENT.get();
        if (t == null) throw new IllegalStateException("Không có tenant trong ngữ cảnh hiện tại");
        return t;
    }

    public static void runAs(String tenantId, Runnable work) {
        String previous = CURRENT.get();
        CURRENT.set(tenantId);
        try { work.run(); }
        finally { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
    }

    static void set(String tenantId) { CURRENT.set(tenantId); }
    static void clear() { CURRENT.remove(); }
}
```

Filter dưới đây lấy tenant từ JWT đã được Spring Security xác thực, và kiểm tra người dùng có thuộc tenant đó không. Nó được đặt sau filter xác thực trong chuỗi filter của Spring Security.

```java
@Component
class TenantFilter extends OncePerRequestFilter {
    private final TenantMembership membership;   // cache: user nào thuộc tenant nào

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

Request không có tenant (trang công khai, health check) đi tiếp mà không có tenant context. Nhờ `require()` và RLS "đóng khi lỗi", mọi truy cập dữ liệu thuộc tenant từ những request đó đều thất bại, thay vì đọc được dữ liệu.

### 4.2 Lớp 1: `@TenantId` của Hibernate

Entity chỉ cần thêm một field đánh dấu `@TenantId`. Để ý ràng buộc duy nhất và index đều bắt đầu bằng `tenant_id`.

```java
@Entity
@Table(name = "orders",
       uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "code"}),
       indexes = @Index(columnList = "tenant_id, created_at"))
public class Order {
    @Id @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;

    @TenantId                                   // Hibernate tự gán khi persist, tự lọc khi đọc
    @Column(name = "tenant_id", nullable = false, updatable = false)
    private String tenantId;

    private String code;                         // "ORD-1001" là duy nhất TRONG một tenant
    // ...
}
```

Vì sao ràng buộc duy nhất phải là `(tenant_id, code)`: mã đơn `ORD-1001` có thể trùng giữa hai cửa hàng. Nếu chỉ đặt `unique(code)`, cửa hàng B không tạo được đơn `ORD-1001`, và thông báo lỗi còn tiết lộ rằng mã đó đã tồn tại ở đâu đó.

Tiếp theo là resolver, nơi báo cho Hibernate biết tenant hiện tại. Spring Boot không tự cấu hình multi-tenancy, nên resolver được đăng ký qua `HibernatePropertiesCustomizer`:

```java
@Component
class TenantResolver implements CurrentTenantIdentifierResolver<String>, HibernatePropertiesCustomizer {
    static final String NO_TENANT = "__none__";   // giá trị không khớp tenant nào

    @Override
    public String resolveCurrentTenantIdentifier() {
        return TenantContext.current().orElse(NO_TENANT);
    }

    @Override
    public boolean validateExistingCurrentSessions() { return true; }

    @Override
    public void customize(Map<String, Object> props) {
        props.put(AvailableSettings.MULTI_TENANT_IDENTIFIER_RESOLVER, this);
    }
}
```

Khi không có tenant, resolver trả một giá trị không thuộc tenant nào, thay vì `null`. Nhờ vậy truy vấn trả về rỗng, thay vì gặp lỗi khó hiểu.

Các thao tác thật sự cần chạy ngoài phạm vi tenant (quản trị nền tảng) nên đi qua một đường riêng, kết nối bằng role riêng, và có audit.

### 4.3 Lớp 2: RLS và đặt biến phiên khi lấy kết nối

Migration dưới đây bật RLS cho bảng `orders`. Migration chạy bằng role owner, còn ứng dụng kết nối bằng role `shopnow_app`, không phải owner.

```sql
alter table orders enable row level security;
alter table orders force row level security;      -- chặn cả owner nếu lỡ dùng nhầm role

create policy tenant_isolation on orders
  using (tenant_id = current_setting('app.tenant_id', true))
  with check (tenant_id = current_setting('app.tenant_id', true));  -- chặn ghi sang tenant khác

grant select, insert, update, delete on orders to shopnow_app;
```

Hai phần của policy có vai trò khác nhau:

- `USING` lọc dòng khi đọc, sửa, xoá;
- `WITH CHECK` chặn việc ghi một dòng có `tenant_id` khác với tenant hiện tại.

Bước tiếp theo là đặt `app.tenant_id` cho mỗi kết nối mà Hibernate dùng. `MultiTenantConnectionProvider` là nơi chính xác nhất để làm việc này, vì Hibernate gọi nó mỗi khi lấy và trả kết nối cho một tenant.

```java
@Component
class RlsConnectionProvider implements MultiTenantConnectionProvider<String>, HibernatePropertiesCustomizer {
    private final DataSource pooled;   // DataSource chung (HikariCP) của các cửa hàng nhỏ

    RlsConnectionProvider(DataSource pooled) { this.pooled = pooled; }

    @Override
    public Connection getConnection(String tenantId) throws SQLException {
        Connection c = pooled.getConnection();
        try (PreparedStatement ps = c.prepareStatement("select set_config('app.tenant_id', ?, false)")) {
            ps.setString(1, tenantId);
            ps.execute();
        } catch (SQLException e) { c.close(); throw e; }
        return c;
    }

    @Override
    public void releaseConnection(String tenantId, Connection c) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute("reset app.tenant_id");   // BẮT BUỘC: kết nối sẽ được dùng cho tenant khác
        } finally { c.close(); }                 // trả về pool
    }

    @Override public Connection getAnyConnection() throws SQLException { return pooled.getConnection(); }
    @Override public void releaseAnyConnection(Connection c) throws SQLException { c.close(); }
    @Override public boolean supportsAggressiveRelease() { return false; }
    @Override public boolean isUnwrappableAs(Class<?> t) { return false; }
    @Override public <T> T unwrap(Class<T> t) { throw new UnsupportedOperationException(); }

    @Override
    public void customize(Map<String, Object> props) {
        props.put(AvailableSettings.MULTI_TENANT_CONNECTION_PROVIDER, this);
    }
}
```

Kết quả: kể cả khi ai đó viết native query quên điều kiện `tenant_id`, PostgreSQL vẫn chỉ trả về dòng của tenant hiện tại.

Hai lưu ý:

- **Nếu `releaseConnection` không chạy được** (kết nối hỏng), pool sẽ loại kết nối đó. Để chắc chắn hơn, có thể cấu hình HikariCP chạy một câu khởi tạo đặt lại biến mỗi khi cấp kết nối.
- **Truy vấn không đi qua Hibernate thì không đi qua provider này.** `JdbcClient` hay `JdbcTemplate` dùng thẳng `DataSource`. Cần một cơ chế tương tự cho chúng, hoặc gom mọi truy cập dữ liệu qua một tầng đã xử lý tenant (mục 5.2).

### 4.4 Database riêng cho khách doanh nghiệp

Khách doanh nghiệp có database riêng. Ta mở rộng provider ở mục 4.3: tra bảng định tuyến xem tenant thuộc gói nào, rồi chọn `DataSource` tương ứng. Đoạn code dưới đây là phần thay đổi:

```java
@Component
class TenantDataSources {
    private final DataSource sharedPool;
    private final Map<String, DataSource> dedicated = new ConcurrentHashMap<>();
    private final TenantDirectory directory;     // tenant -> gói, thông tin kết nối (từ DB quản trị)

    TenantDataSources(DataSource sharedPool, TenantDirectory directory) {
        this.sharedPool = sharedPool; this.directory = directory;
    }

    DataSource forTenant(String tenantId) {
        TenantInfo info = directory.get(tenantId);
        if (!info.dedicated()) return sharedPool;
        return dedicated.computeIfAbsent(tenantId, id -> {
            HikariConfig cfg = new HikariConfig();
            cfg.setJdbcUrl(info.jdbcUrl());
            cfg.setUsername(info.username());
            cfg.setPassword(info.password());          // lấy từ secret manager, không lưu trong code
            cfg.setMaximumPoolSize(10);
            cfg.setPoolName("tenant-" + id);
            return new HikariDataSource(cfg);
        });
    }
}
```

Cách ghép vào provider: trong `getConnection(tenantId)`, provider gọi `tenantDataSources.forTenant(tenantId).getConnection()`. Với database riêng, vẫn có thể đặt `app.tenant_id` và giữ RLS, để code chạy giống hệt nhau ở cả hai mô hình.

Ba hệ quả cần tính trước:

- **Mọi database phải có cùng schema.** Vì vậy migration (Flyway) phải chạy cho **từng** database khi deploy (mục 7).
- **Số kết nối nhân lên.** Với 20 database riêng, mỗi pool 10 kết nối, mỗi instance service mở tới 200 kết nối. Nhân với số instance, đây là con số phải tính trước với database.
- **Mật khẩu của từng database** phải lấy từ secret manager, không lưu trong code.

### 4.5 Truyền tenant sang thread khác và vào job nền

`TaskDecorator` chép tenant và MDC từ thread gọi sang thread thực thi, rồi dọn sạch sau khi chạy. Spring Boot tự áp dụng bean `TaskDecorator` này cho executor mặc định của `@Async`.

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
            } finally {
                MDC.clear();
            }
        };
    };
}
```

Job nền không có request, nên phải đặt tenant **tường minh** cho từng tenant mà nó xử lý. Đoạn code dưới đây là job gửi email nhắc giỏ hàng bị bỏ quên, chạy cho mọi cửa hàng:

```java
@Scheduled(cron = "0 0 9 * * *")
void remindAbandonedCarts() {
    for (String tenantId : tenantDirectory.activeTenantIds()) {
        try {
            TenantContext.runAs(tenantId, () -> cartReminderService.remindAll());  // mọi truy vấn trong đây chỉ thấy tenant này
        } catch (RuntimeException e) {
            log.error("Nhắc giỏ hàng lỗi, tenant={}", tenantId, e);   // một tenant lỗi không dừng tenant khác
        }
    }
}
```

Hai điểm trong job: mỗi vòng lặp chạy bên trong `runAs`, nên mọi truy vấn chỉ thấy đúng một tenant; và lỗi của một tenant được bắt riêng, không làm dừng các tenant khác.

**Với Kafka**, quy trình gồm ba bước:

1. producer đặt tenant vào header của message;
2. consumer đọc header, kiểm tra tenant đó tồn tại và đang hoạt động;
3. consumer xử lý message bên trong `TenantContext.runAs(...)`.

Không bao giờ lấy tenant từ nội dung message do client gửi lên mà không kiểm tra.

### 4.6 Khoá cache luôn có tenant

Cache là nơi rò rỉ phổ biến, vì nó nằm ngoài database, và không có RLS nào bảo vệ. Đoạn code dưới đây dùng một `KeyGenerator` tự thêm tenant vào mọi khoá, thay vì trông chờ từng `@Cacheable` tự nhớ thêm:

```java
@Bean("tenantKeyGenerator")
KeyGenerator tenantKeyGenerator() {
    return (target, method, params) ->
            TenantContext.require() + ":" + method.getName() + ":" + Arrays.deepToString(params);
}

@Cacheable(cacheNames = "store-settings", keyGenerator = "tenantKeyGenerator")
public StoreSettings settings() { /* ... */ }
```

Hai điểm quan trọng:

- `TenantContext.require()` ném lỗi nếu thiếu tenant, nên không thể vô tình tạo ra một khoá dùng chung cho mọi tenant.
- Hãy đặt `tenantKeyGenerator` làm mặc định qua `CachingConfigurer`, để mọi cache đều dùng nó. Cache nào thật sự dùng chung (ví dụ danh mục tỉnh thành) thì khai báo riêng, một cách tường minh.

### 4.7 Test cách ly như một yêu cầu bắt buộc

Cách ly giữa tenant phải được kiểm chứng tự động, không chỉ bằng review. Test dưới đây tạo dữ liệu cho tenant A, rồi xác nhận tenant B không đọc được, không sửa được dữ liệu đó, kể cả qua native query.

```java
@SpringBootTest
@Testcontainers
class TenantIsolationTest {
    @Container @ServiceConnection
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16");

    @Autowired OrderService orders;
    @Autowired OrderRepository repo;

    @Test
    void tenantCannotSeeOrModifyAnotherTenantsOrders() {
        Long idOfA = callAs("t_A", () -> orders.create("ORD-1001").getId());

        callAs("t_B", () -> {
            assertThat(repo.findById(idOfA)).isEmpty();                    // Hibernate hoặc RLS chặn
            assertThat(repo.countAllNative()).isZero();                    // native query: lớp RLS
            assertThatThrownBy(() -> orders.cancel(idOfA))
                    .isInstanceOf(OrderNotFoundException.class);           // 404, không phải 403
            return null;
        });
    }

    private <T> T callAs(String tenant, Supplier<T> work) {
        AtomicReference<T> result = new AtomicReference<>();
        TenantContext.runAs(tenant, () -> result.set(work.get()));
        return result.get();
    }
}
```

Hai lưu ý để test có giá trị thật:

- **Phải kết nối bằng role ứng dụng.** Để test thật sự kiểm tra RLS, Testcontainers phải tạo một role ứng dụng không phải owner (qua script khởi tạo), và ứng dụng phải kết nối bằng role đó.
- **Trả 404, không phải 403**, khi truy cập dữ liệu của tenant khác. 403 sẽ tiết lộ rằng id đó có tồn tại.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây là nguyên nhân phổ biến nhất gây rò rỉ dữ liệu giữa các tenant, và gây sự cố hiệu năng trong hệ thống multi-tenant.

### 5.1 Tenant context không được dọn, thread mang tenant cũ

- **Triệu chứng:** thỉnh thoảng một cửa hàng thấy đơn của cửa hàng khác, hoặc đơn mới bị ghi vào nhầm cửa hàng; không tái hiện được khi test.
- **Nguyên nhân:** có ba khả năng:
  - đặt `TenantContext` mà không xoá trong `finally`;
  - `TaskDecorator` chép context sang nhưng không dọn sau khi chạy;
  - một exception làm bỏ qua bước dọn.
- **Cách phát hiện:** ghi log cả `tenant` trong MDC lẫn tenant trong dữ liệu, và cảnh báo khi hai giá trị khác nhau. Viết test chạy nhiều request của nhiều tenant xen kẽ nhau trên ít thread.
- **Cách sửa:**
  - chỉ đặt context qua API có dọn dẹp tự động (`runAs`, filter có `finally`);
  - không cho đặt tuỳ ý (method `set` chỉ có phạm vi package);
  - RLS với `WITH CHECK` chặn việc ghi sang tenant khác, ngay cả khi context bị sai.

:::pitfall Một lớp phòng thủ là không đủ
Mỗi lớp đều có lỗ hổng riêng: `@TenantId` không lọc native query; RLS không bảo vệ cache hay file; kiểm tra trong code phụ thuộc vào việc lập trình viên nhớ.

Cách ly tenant cần ít nhất hai lớp độc lập ở tầng dữ liệu, cộng với test tự động chứng minh chúng hoạt động.
:::

### 5.2 Truy cập dữ liệu đi vòng qua lớp lọc

- **Triệu chứng:** báo cáo viết bằng native SQL hoặc `JdbcTemplate` trả dữ liệu của mọi tenant.
- **Nguyên nhân:** có ba lỗ hổng chồng lên nhau:
  - `@TenantId` chỉ áp dụng cho truy vấn đi qua Hibernate;
  - `JdbcTemplate` dùng thẳng `DataSource`, không đi qua `MultiTenantConnectionProvider`, nên biến phiên không được đặt;
  - nếu ứng dụng kết nối bằng role owner, RLS cũng không có tác dụng.
- **Cách phát hiện:** test cách ly gọi tới mọi repository và query service; rà soát mọi chỗ dùng `JdbcTemplate`, `createNativeQuery`, `@Query(nativeQuery = true)`.
- **Cách sửa:**
  - kết nối bằng role không phải owner, và bật `FORCE ROW LEVEL SECURITY`;
  - bọc `DataSource` chung, để mọi kết nối (kể cả của `JdbcTemplate`) đều được đặt biến phiên theo tenant hiện tại;
  - đặt quy tắc review bắt buộc cho native query.

### 5.3 Ràng buộc và index thiếu `tenant_id`

- **Triệu chứng:** cửa hàng mới không tạo được sản phẩm vì "SKU đã tồn tại", dù họ chưa có sản phẩm nào; truy vấn của cửa hàng nhỏ chậm như của cửa hàng lớn.
- **Nguyên nhân:**
  - đặt `unique(sku)` thay vì `unique(tenant_id, sku)`;
  - index trên `created_at` mà không có `tenant_id` đứng đầu, nên database phải quét dữ liệu của mọi tenant.
- **Cách phát hiện:** rà soát schema: mọi ràng buộc duy nhất và mọi index của bảng thuộc tenant đều phải có `tenant_id` đứng đầu; chạy `EXPLAIN` cho truy vấn của một tenant nhỏ.
- **Cách sửa:** sửa ràng buộc và index; thêm bước kiểm tra tự động trong CI, quét schema tìm ràng buộc thiếu `tenant_id`.

### 5.4 Noisy neighbor

- **Triệu chứng:** mỗi tối lúc 20 giờ, toàn bộ cửa hàng nhỏ cùng chậm; trùng với giờ một khách doanh nghiệp chạy xuất báo cáo.
- **Nguyên nhân:** tài nguyên dùng chung (connection pool, CPU của database, thread) không có giới hạn theo tenant.
- **Cách phát hiện:** metric theo tenant về số request, thời gian truy vấn, số kết nối đang dùng; slow query log có mã tenant (qua `application_name` hoặc comment SQL).
- **Cách sửa:**
  - giới hạn tần suất và số việc đồng thời theo tenant;
  - đưa tác vụ nặng vào hàng đợi có giới hạn theo tenant;
  - chuyển tenant lớn sang database riêng. Đây chính là lợi ích lớn nhất của mô hình lai.

### 5.5 Migration chậm khi có nhiều schema hoặc database

- **Triệu chứng:** deploy mất hàng giờ vì Flyway chạy tuần tự cho 400 schema; một schema lỗi giữa chừng để hệ thống ở trạng thái nửa cũ, nửa mới.
- **Nguyên nhân:** với mô hình schema riêng hay database riêng, số lần migration nhân lên theo số tenant.
- **Cách phát hiện:** thời gian migration tăng tuyến tính theo số tenant; có schema đang ở phiên bản khác với các schema còn lại.
- **Cách sửa:**
  - viết migration tương thích ngược (expand/contract), để code mới chạy được với cả schema cũ lẫn mới;
  - chạy migration song song có giới hạn, và theo dõi phiên bản của từng tenant;
  - giữ số silo ít, để phần lớn tenant nằm ở bảng chung.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh ba mô hình theo các tiêu chí vận hành và đưa ra cây quyết định.

| Tiêu chí | Database riêng | Schema riêng | Bảng chung + RLS |
|---|---|---|---|
| Rủi ro rò rỉ do lỗi code | Rất thấp | Thấp (lỗi đặt schema) | Trung bình, giảm mạnh nhờ RLS |
| Sao lưu, khôi phục một tenant | Dễ | Trung bình (`pg_dump -n`) | Khó (lọc theo `tenant_id`) |
| Xoá toàn bộ dữ liệu một tenant | `DROP DATABASE` | `DROP SCHEMA` | `DELETE` trên mọi bảng, dễ sót |
| Migration | Nhân theo số tenant | Nhân theo số tenant | Một lần |
| Kết nối database | Pool riêng mỗi tenant | Pool chung | Pool chung |
| Noisy neighbor | Cách ly tốt | Chung CPU, I/O | Chung mọi thứ |
| Báo cáo xuyên tenant (cho nền tảng) | Khó | Trung bình | Dễ |
| Số tenant hợp lý | Vài chục | Vài trăm | Hàng nghìn trở lên |

**Phân giải tenant: subdomain, header hay token?**

| Nguồn | Ưu điểm | Rủi ro |
|---|---|---|
| Claim trong JWT đã ký | Đáng tin, gắn với người dùng | Đổi tenant phải đổi token |
| Subdomain | Thân thiện, rõ ràng trên giao diện | Phải đối chiếu với quyền của người dùng |
| Header tuỳ ý (`X-Tenant-Id`) | Đơn giản | Client tự đặt được; chỉ dùng giữa service nội bộ đã xác thực |

**Cây quyết định:**

```text
Có yêu cầu tuân thủ đòi tách vật lý (database, khoá mã hoá riêng)?
  ├─ Có -> database riêng cho những tenant đó (silo)
  └─ Không -> số tenant?
              ├─ Hàng nghìn, nhỏ  -> bảng chung + @TenantId + RLS (pool)
              ├─ Vài chục tới vài trăm, cần tách mức trung bình -> schema riêng
              └─ Cả hai loại -> lai: pool cho gói thường, silo cho gói doanh nghiệp
Mọi trường hợp: ≥ 2 lớp phòng thủ, test cách ly tự động, tenant trong cache, log, message
```

## 7. Vận hành production

Mục này tập trung vào giám sát, giới hạn tài nguyên, vòng đời tenant và một case study rò rỉ dữ liệu.

**Quan sát theo tenant mà không làm nổ số chuỗi metric:**

- **Log:** mọi dòng log có `tenant` trong MDC, ở dạng JSON để lọc được.
- **Metric:** cẩn thận với số chuỗi metric. Gắn tag `tenant` cho **mọi** tenant, khi có vài nghìn tenant, sẽ tạo ra hàng chục nghìn chuỗi thời gian và làm quá tải hệ thống metric. Thường chỉ gắn tag cho nhóm tenant (gói dịch vụ) và cho top N tenant lớn nhất; chi tiết của từng tenant lấy từ log hoặc một bảng thống kê riêng.
- **Database:** đặt `application_name` hoặc comment SQL chứa mã tenant, để slow query log và `pg_stat_activity` cho biết truy vấn chậm thuộc tenant nào.

**Giới hạn tài nguyên theo tenant:**

| Tài nguyên | Cơ chế | Ví dụ ngưỡng (minh hoạ) |
|---|---|---|
| Request API | Rate limit theo tenant ở gateway | Gói thường 50 request/giây |
| Tác vụ nặng (xuất báo cáo) | Hàng đợi, tối đa N việc đồng thời mỗi tenant | 2 việc đồng thời |
| Truy vấn | `statement_timeout` theo role hoặc theo loại tác vụ | 5 giây cho API, 5 phút cho báo cáo |
| Dung lượng | Hạn mức lưu trữ theo gói | Theo hợp đồng |

**Vòng đời tenant:**

- **Tạo tenant:** ghi vào thư mục tenant (bảng quản trị), tạo dữ liệu mặc định. Với silo, còn phải tạo database, chạy migration, và kiểm tra kết nối trước khi kích hoạt.
- **Chuyển gói** từ bảng chung sang database riêng:
  1. bật chế độ chỉ đọc cho tenant trong lúc chuyển;
  2. sao chép dữ liệu theo `tenant_id`, rồi đối soát số lượng;
  3. chuyển định tuyến trong thư mục tenant, vào thời điểm ít truy cập.
- **Xoá tenant:** xuất dữ liệu cho khách nếu hợp đồng yêu cầu; xoá trên mọi bảng và mọi kho (S3, cache, chỉ mục tìm kiếm, bản sao lưu theo chính sách lưu giữ). Cần có checklist, vì với bảng chung rất dễ sót.

**Checklist cách ly trước mỗi bản phát hành:**

- Test cách ly tự động chạy cho mọi repository và endpoint có dữ liệu tenant.
- Ứng dụng kết nối bằng role không phải owner, không có `BYPASSRLS`; mọi bảng thuộc tenant có RLS bật và `FORCE`.
- Mọi ràng buộc duy nhất và index có `tenant_id` đứng đầu.
- Mọi cache dùng key generator có tenant; mọi message có header tenant được kiểm tra.
- Job nền đặt tenant tường minh cho từng tenant.

**Case study (kịch bản minh hoạ):**

- **Hiện tượng:** sau khi thêm cache cho trang cài đặt cửa hàng, một số chủ cửa hàng thấy logo và số điện thoại của cửa hàng khác, kéo dài vài phút.
- **Nguyên nhân:** `@Cacheable("store-settings")` không khai báo `key`. Method không có tham số, nên khoá mặc định là rỗng, và **mọi tenant dùng chung một mục cache**. Database có RLS đầy đủ, nhưng cache nằm ngoài database.
- **Ứng phó:** tắt cache bằng cờ cấu hình trong 10 phút; xoá toàn bộ cache; xác định danh sách tenant bị ảnh hưởng từ log truy cập (nhờ có `tenant` trong MDC); thông báo theo quy trình sự cố bảo mật.
- **Sửa lâu dài:** đặt key generator có tenant làm mặc định cho mọi cache; dùng `require()` để ném lỗi khi thiếu tenant; thêm vào test cách ly kịch bản "hai tenant gọi cùng một endpoint có cache".

## 8. Góc phỏng vấn

Multi-tenancy là câu hỏi thiết kế điển hình ở vòng Senior. Không có đáp án duy nhất; người phỏng vấn đánh giá cách bạn cân nhắc, và độ sâu hiểu biết của bạn về cách ly.

:::interview "Thiết kế multi-tenant cho một SaaS: database riêng, schema riêng hay cột tenant_id?"
**Câu trả lời tốt:**

1. **Hỏi yêu cầu trước:** số tenant, độ chênh lệch kích thước giữa các tenant, yêu cầu tuân thủ, nhu cầu sao lưu và xoá riêng.
2. **So sánh ba mô hình:**
   - **Database riêng:** cách ly tốt nhất, dễ sao lưu và xoá theo tenant; nhưng migration và connection pool nhân theo số tenant, chỉ hợp với vài chục tenant.
   - **Schema riêng:** ở giữa; trở nên khó quản lý khi lên tới hàng trăm, hàng nghìn schema.
   - **Bảng chung với `tenant_id`:** rẻ, chỉ một lần migration, hợp với hàng nghìn tenant nhỏ. Nhưng cách ly dựa vào phần mềm, nên cần nhiều lớp: `@TenantId` của Hibernate, RLS của PostgreSQL, ràng buộc và index có `tenant_id`.
3. **Đề xuất thực tế:** mô hình lai. Bảng chung cho gói thường, database riêng cho khách doanh nghiệp, cùng một bộ code nhờ `MultiTenantConnectionProvider` định tuyến theo tenant.

**Câu trả lời bị trừ điểm:** chọn ngay một mô hình mà không hỏi yêu cầu, hoặc "thêm `where tenant_id` vào mọi query là đủ".
:::

:::interview "Làm sao đảm bảo tenant A không bao giờ đọc được dữ liệu tenant B?"
**Câu trả lời tốt:** dùng nhiều lớp phòng thủ độc lập.

- **Xác định tenant:** lấy từ claim trong token đã ký; kiểm tra người dùng thuộc tenant đó; đặt vào context, có dọn dẹp trong `finally`.
- **Tầng dữ liệu, lớp 1:** `@TenantId` của Hibernate tự lọc khi đọc và tự gán khi ghi.
- **Tầng dữ liệu, lớp 2:** RLS của PostgreSQL, với role ứng dụng không phải owner, bật `FORCE ROW LEVEL SECURITY`; biến phiên được đặt khi lấy kết nối và xoá khi trả. Nhờ vậy, quên điều kiện vẫn không thấy được gì.
- **Ngoài database:** khoá cache có tenant; message có header tenant được kiểm tra; job nền đặt tenant tường minh cho từng tenant; `TaskDecorator` cho code bất đồng bộ.
- **Không tiết lộ:** trả 404 thay vì 403.
- **Chứng minh bằng test:** test cách ly tự động cho mọi repository, chạy với role thật trên PostgreSQL thật.

**Câu trả lời bị trừ điểm:** chỉ dựa vào filter ở controller, hoặc không nghĩ tới cache, job nền và thread pool.
:::

## Key takeaways

- Chọn database riêng, schema riêng hay bảng chung theo số tenant, yêu cầu tuân thủ và vận hành; mô hình lai thường hợp lý nhất.
- Xác định tenant từ token đã ký, kiểm tra thành viên, đặt context có dọn dẹp; thiếu tenant thì phải thất bại, không được thấy tất cả.
- Bảng chung cần ít nhất hai lớp: `@TenantId` của Hibernate và RLS của PostgreSQL với role không phải owner, `FORCE`.
- `MultiTenantConnectionProvider` đặt biến phiên hoặc chọn database theo tenant; bước xoá khi trả kết nối là bắt buộc.
- Tenant phải đi theo mọi đường: async, job nền, Kafka, cache, log; ràng buộc duy nhất và index có `tenant_id` đứng đầu.
- Cách ly phải được chứng minh bằng test tự động; giới hạn tài nguyên theo tenant để tránh noisy neighbor.
