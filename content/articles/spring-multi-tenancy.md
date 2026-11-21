---
id: art-spring-multi-tenancy
slug: spring-multi-tenancy
title: "Multi-tenant SaaS với Spring Boot: tách dữ liệu theo tenant, Hibernate, RLS và rò rỉ"
summary: "Thiết kế multi-tenant cho SaaS trên Spring Boot: database, schema hay cột tenant_id; tenant context, @TenantId và MultiTenantConnectionProvider, Row-Level Security của PostgreSQL và cách chặn rò rỉ giữa tenant."
topic: spring
subtopic: "Data JPA"
level: expert
readTimeMin: 32
tags: [multi-tenancy, saas, hibernate, row-level-security, tenant-isolation, postgresql]
updatedAt: 2026-11-22
relatedQuestions: [q-spring-47, q-spring-48]
relatedArticles: [spring-data-jpa-queries, spring-transactional, spring-concurrency-models, authorization-models]
---

Trong một sản phẩm SaaS, lỗi tệ nhất không phải là sập hệ thống mà là khách hàng A nhìn thấy dữ liệu của khách hàng B. Một câu truy vấn quên điều kiện `tenant_id`, một khoá cache thiếu mã tenant, một thread trong pool còn giữ tenant của request trước: mỗi lỗi nhỏ đó đều đủ để thành sự cố bảo mật phải báo cáo cho mọi khách hàng. Bài này đi từ lựa chọn kiến trúc dữ liệu tới cách cài đặt nhiều lớp phòng thủ trong Spring Boot, Hibernate và PostgreSQL, kèm cách vận hành khi số tenant tăng lên hàng nghìn.

## 1. Tổng quan: multi-tenancy là gì và tại sao khó

Mục này trả lời: multi-tenancy giải quyết bài toán kinh doanh gì, có những mô hình tách dữ liệu nào, và vì sao đây là bài toán của cả kiến trúc chứ không chỉ một annotation.

### 1.1 Vấn đề cần giải quyết

ShopNow mở rộng thành **ShopNow Commerce Cloud**: một nền tảng cho người bán tự mở cửa hàng trực tuyến. Sau một năm có khoảng 3.000 cửa hàng nhỏ (vài trăm đơn mỗi tháng) và 20 khách hàng doanh nghiệp (hàng trăm nghìn đơn mỗi tháng, có yêu cầu riêng về lưu trữ dữ liệu). Mọi cửa hàng dùng chung một bộ service.

Đội phải trả lời cùng lúc nhiều câu hỏi:

- Lưu dữ liệu 3.020 cửa hàng thế nào để chi phí hợp lý mà không lẫn lộn?
- Làm sao đảm bảo mọi truy vấn, mọi job nền, mọi khoá cache đều chỉ chạm tới dữ liệu của đúng cửa hàng?
- Một khách doanh nghiệp chạy báo cáo nặng thì 3.000 cửa hàng nhỏ có bị chậm theo không?
- Khách doanh nghiệp yêu cầu dữ liệu nằm trong database riêng, có thể sao lưu và xoá riêng: có làm được mà không phải duy trì hai bộ code?

### 1.2 Multi-tenancy là gì

**Multi-tenancy** là kiến trúc trong đó **một bộ phần mềm** phục vụ **nhiều khách hàng độc lập** (gọi là **tenant**), mỗi tenant chỉ thấy dữ liệu và cấu hình của mình, như thể họ dùng một hệ thống riêng.

Hình dung một toà chung cư. Mọi căn hộ dùng chung móng, thang máy, đường điện (hạ tầng, code), nhưng mỗi hộ có cửa và chìa khoá riêng (cách ly dữ liệu). Có ba cách xây: mỗi hộ một căn nhà riêng biệt (database riêng), một toà nhà chia căn hộ (schema riêng), hay một sảnh lớn chia bằng vách ngăn và bảng tên (cột `tenant_id` trong bảng chung). Càng dùng chung nhiều thì càng rẻ, nhưng một vách ngăn hỏng là lộ cả hai bên. Phép so sánh đúng ở chỗ mức cách ly và chi phí tỉ lệ nghịch với nhau.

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

- **Nền tảng SaaS** cho doanh nghiệp: quản lý bán hàng, CRM, kế toán, nhân sự, mỗi công ty là một tenant.
- **Marketplace và nền tảng thương mại** cho người bán tự vận hành cửa hàng.
- **Nền tảng nội bộ dùng chung** cho nhiều đơn vị, công ty con trong một tập đoàn.
- **Sản phẩm B2B có gói dịch vụ**: gói thường dùng chung hạ tầng, gói doanh nghiệp có hạ tầng riêng.

Các sản phẩm SaaS lớn như Salesforce được biết đến với mô hình dữ liệu dùng chung ở quy mô rất lớn; nhiều nhà cung cấp khác chọn mô hình lai, tách khách hàng lớn ra hạ tầng riêng.

### 1.4 Vì sao chọn mô hình nào (và khi nào không cần multi-tenancy)

| Mô hình | Cách ly | Chi phí mỗi tenant | Vận hành | Hợp khi |
|---|---|---|---|---|
| **Database riêng** | Cao nhất: sao lưu, khôi phục, xoá riêng | Cao | Nặng: migration, pool kết nối, giám sát nhân theo số tenant | Ít tenant lớn, yêu cầu tuân thủ nghiêm |
| **Schema riêng** | Trung bình: cùng database, khác namespace | Trung bình | Migration lặp cho mỗi schema; nghìn schema là khó | Vài chục tới vài trăm tenant |
| **Bảng chung + `tenant_id`** | Phụ thuộc code và database (RLS) | Thấp nhất | Một schema, một migration | Hàng nghìn tenant nhỏ |
| **Lai** | Theo từng nhóm khách | Theo gói | Phải hỗ trợ hai cơ chế | Có cả khách nhỏ lẫn khách doanh nghiệp |

**Khi nào không cần multi-tenancy trong code:**

- Số khách hàng ít và mỗi khách sẵn sàng trả cho hệ thống riêng: triển khai một bản cho mỗi khách (single-tenant), tự động hoá việc triển khai thay vì phức tạp hoá code.
- Dữ liệu không thuộc về khách nào (catalog sản phẩm công khai, tỉ giá): không cần cột `tenant_id`.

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

**Mô hình tư duy:** mọi đường đi của dữ liệu đều phải mang theo tenant: request HTTP, truy vấn database, khoá cache, message Kafka, file trên S3, log, metric, job nền. Hỏi cho từng đường: **tenant được xác định ở đâu**, **ai đảm bảo nó được áp dụng**, và **nếu quên thì lớp nào chặn lại**. Một thiết kế chỉ dựa vào "lập trình viên nhớ thêm `where tenant_id = ?`" là thiết kế sẽ rò rỉ.

## 3. Cơ chế hoạt động

Mục này đi qua cách tenant được xác định và lan qua từng tầng, cách Hibernate và PostgreSQL thực thi cách ly, và những chỗ tenant context hay bị mất.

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

1. **Xác định tenant.** Nguồn đáng tin nhất là claim trong token đã được ký (JWT do hệ thống xác thực phát hành). Subdomain (`minh-anh.shopnow.app`) tiện cho giao diện, nhưng phải đối chiếu với quyền của người dùng: người dùng của tenant A có thể gõ subdomain của tenant B.
2. **Kiểm tra thành viên.** Người dùng có thuộc tenant đó không, với vai trò gì. Nhân viên hỗ trợ của nền tảng truy cập nhiều tenant phải qua cơ chế riêng có ghi audit.
3. **Đặt tenant context** vào một biến gắn với luồng xử lý (thường là `ThreadLocal`) và vào MDC để log có mã tenant.
4. **Áp dụng ở tầng dữ liệu**: ORM thêm điều kiện, database kiểm tra lần nữa.
5. **Dọn dẹp** trong `finally`, vì thread được tái sử dụng.

### 3.2 Hibernate xử lý multi-tenancy thế nào

Hibernate 6 hỗ trợ hai nhóm cơ chế, có thể dùng kết hợp:

**a) Bảng chung với `@TenantId`.** Khi mở một `Session`, Hibernate gọi `CurrentTenantIdentifierResolver.resolveCurrentTenantIdentifier()` để biết tenant hiện tại. Với mọi entity có field `@TenantId`:

- Truy vấn HQL/JPQL và Criteria (kể cả derived query của Spring Data) được thêm điều kiện `tenant_id = :tenant`.
- Khi `persist`, field `@TenantId` được tự gán bằng tenant hiện tại.
- Với tải entity trực tiếp theo id (`find`, `findById`), hành vi lọc phụ thuộc phiên bản Hibernate; hãy kiểm chứng bằng test cách ly (mục 4.7) thay vì giả định, và để RLS ở lớp dưới đảm bảo kết quả.

Giới hạn quan trọng: **native SQL không được lọc tự động**, và bất cứ ai có thể đặt tenant context khác (job nền chạy sai) vẫn đọc được dữ liệu tenant đó. Đây là lý do cần lớp thứ hai.

**b) Kết nối theo tenant với `MultiTenantConnectionProvider`.** Khi `Session` cần kết nối, Hibernate gọi `getConnection(tenantId)` thay vì lấy kết nối chung; khi xong thì gọi `releaseConnection(tenantId, connection)`. Bạn quyết định làm gì trong đó:

- **Database riêng**: chọn `DataSource` của tenant và lấy kết nối từ pool của nó.
- **Schema riêng**: lấy kết nối chung rồi `connection.setSchema("t_102")`; khi trả phải đặt lại.
- **Bảng chung**: lấy kết nối chung rồi đặt biến phiên `app.tenant_id` để RLS dùng; khi trả phải xoá.

Hệ quả thực tế: vì kết nối được trả về pool và dùng lại cho tenant khác, **bước dọn dẹp trong `releaseConnection` quan trọng ngang với bước thiết lập**. Quên xoá biến phiên hay schema là kết nối tiếp theo mang tenant cũ.

### 3.3 Row-Level Security: lớp phòng thủ ở database

**Row-Level Security** của PostgreSQL cho phép gắn **chính sách** (policy) vào bảng: mỗi câu lệnh chỉ thấy và chỉ sửa được những dòng thoả điều kiện của chính sách, bất kể câu SQL viết thế nào.

```text
 Ứng dụng đặt: select set_config('app.tenant_id', 't_102', false)
 Câu SQL:      select * from orders where status = 'PAID'      (quên tenant_id)
 PostgreSQL:   select * from orders where status = 'PAID'
                 AND tenant_id = current_setting('app.tenant_id', true)   <- policy
 Kết quả:      chỉ đơn của t_102
```

Các quy tắc cần nhớ:

1. RLS chỉ có hiệu lực khi bảng bật `ENABLE ROW LEVEL SECURITY` và có policy.
2. **Chủ sở hữu bảng** (owner) mặc định bỏ qua RLS, trừ khi bật thêm `FORCE ROW LEVEL SECURITY`. Superuser và role có thuộc tính `BYPASSRLS` luôn bỏ qua. Vì vậy ứng dụng phải kết nối bằng một role riêng, **không** phải owner của bảng và không phải superuser; migration chạy bằng role owner.
3. `current_setting('app.tenant_id', true)` trả `NULL` khi biến chưa được đặt; điều kiện so sánh với `NULL` là không đúng, nên quên đặt tenant thì **không thấy dòng nào**, thay vì thấy tất cả. Đây là hành vi "đóng khi lỗi" (fail closed) mong muốn.
4. `set_config(name, value, false)` giữ giá trị suốt phiên kết nối; `true` chỉ trong transaction hiện tại (tương đương `SET LOCAL`). Với pool kết nối, hoặc dùng mức transaction, hoặc dọn sạch khi trả kết nối.

Chi phí: policy được thêm vào mọi truy vấn như một điều kiện `WHERE`; với index bắt đầu bằng `tenant_id`, chi phí thường nhỏ. Nhưng điều kiện phức tạp trong policy (gọi hàm, truy vấn con) có thể làm kế hoạch truy vấn xấu đi.

### 3.4 Tenant context hay bị mất ở đâu

`ThreadLocal` chỉ sống trên thread đã đặt nó. Mọi lần công việc chuyển sang thread khác hoặc bắt đầu không từ request HTTP, tenant context phải được truyền hoặc đặt lại một cách tường minh:

| Đường đi | Vì sao mất | Cách xử lý |
|---|---|---|
| `@Async`, `CompletableFuture`, executor | Chạy trên thread khác | `TaskDecorator` chép context và dọn sau khi chạy |
| Virtual thread tạo mới | Không thừa hưởng `ThreadLocal` của thread cha (trừ `InheritableThreadLocal`) | Truyền tường minh |
| Kafka consumer | Không có request HTTP | Đọc tenant từ header của message, kiểm tra hợp lệ, đặt context cho từng message |
| `@Scheduled`, job batch | Không có request; thường xử lý nhiều tenant | Lặp qua từng tenant, đặt context cho từng vòng |
| Cache (`@Cacheable`) | Khoá cache không chứa tenant | Khoá luôn có tiền tố tenant |
| Gọi service khác | Service kia không biết tenant | Truyền qua token hoặc header được ký |

Hệ quả: một thread trong pool chưa được dọn mang theo tenant của lần dùng trước. Với `@TenantId` và RLS, điều đó nghĩa là công việc tiếp theo đọc và **ghi** dữ liệu vào nhầm tenant, một lỗi khó phát hiện hơn nhiều so với lỗi "không có tenant".

## 4. Sử dụng trong thực tế

Mục này cài đặt mô hình lai cho ShopNow Commerce Cloud: cửa hàng nhỏ dùng bảng chung với hai lớp phòng thủ, khách doanh nghiệp có database riêng, cùng một bộ code.

### 4.1 TenantContext và filter xác định tenant

Đầu tiên là chỗ lưu tenant của luồng hiện tại. Để ý method `require()` ném lỗi khi thiếu tenant, và `runAs` tự dọn dẹp.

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

Filter dưới đây lấy tenant từ JWT đã được Spring Security xác thực và kiểm tra người dùng có thuộc tenant đó. Nó được đặt sau filter xác thực trong chuỗi của Spring Security.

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

Request không có tenant (trang công khai, health check) đi tiếp mà không có tenant context. Nhờ `require()` và RLS "đóng khi lỗi", mọi truy cập dữ liệu thuộc tenant từ những request đó đều thất bại thay vì đọc được dữ liệu.

### 4.2 Lớp 1: `@TenantId` của Hibernate

Entity chỉ cần một field đánh dấu `@TenantId`. Để ý ràng buộc duy nhất và index đều bắt đầu bằng `tenant_id`.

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

Mã đơn `ORD-1001` có thể trùng giữa hai cửa hàng, nên ràng buộc duy nhất phải là `(tenant_id, code)`. Nếu chỉ `unique(code)`, cửa hàng B không tạo được đơn `ORD-1001`, và thông báo lỗi còn tiết lộ rằng mã đó đã tồn tại ở đâu đó.

Resolver báo cho Hibernate tenant hiện tại. Spring Boot không tự cấu hình multi-tenancy, nên đăng ký nó qua `HibernatePropertiesCustomizer`.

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

Khi không có tenant, resolver trả một giá trị không thuộc tenant nào thay vì `null`, để truy vấn trả rỗng chứ không lỗi khó hiểu. Các thao tác thật sự cần chạy ngoài tenant (quản trị nền tảng) nên đi qua đường riêng, kết nối bằng role riêng, có audit.

### 4.3 Lớp 2: RLS và đặt biến phiên khi lấy kết nối

Migration dưới đây bật RLS cho bảng `orders`. Nó chạy bằng role owner; ứng dụng kết nối bằng role `shopnow_app` không phải owner.

```sql
alter table orders enable row level security;
alter table orders force row level security;      -- chặn cả owner nếu lỡ dùng nhầm role

create policy tenant_isolation on orders
  using (tenant_id = current_setting('app.tenant_id', true))
  with check (tenant_id = current_setting('app.tenant_id', true));  -- chặn ghi sang tenant khác

grant select, insert, update, delete on orders to shopnow_app;
```

`USING` lọc dòng khi đọc, sửa, xoá; `WITH CHECK` chặn ghi dòng có `tenant_id` khác tenant hiện tại. Giờ cần đặt `app.tenant_id` cho mỗi kết nối Hibernate dùng. `MultiTenantConnectionProvider` là chỗ chính xác nhất, vì Hibernate gọi nó mỗi khi lấy và trả kết nối cho một tenant.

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

Kết quả: kể cả khi ai đó viết native query quên `tenant_id`, PostgreSQL vẫn chỉ trả dòng của tenant hiện tại. Nếu `releaseConnection` không chạy được (kết nối hỏng), pool sẽ loại kết nối đó; để chắc chắn hơn nữa, có thể cấu hình HikariCP chạy câu khởi tạo đặt lại biến khi cấp kết nối. Lưu ý: truy vấn không đi qua Hibernate (`JdbcClient`, `JdbcTemplate` dùng thẳng `DataSource`) **không** đi qua provider này, nên cần cơ chế tương tự cho chúng, hoặc gom mọi truy cập dữ liệu qua một tầng đã xử lý tenant.

### 4.4 Database riêng cho khách doanh nghiệp

Khách doanh nghiệp có database riêng. Mở rộng provider ở mục 4.3: tra bảng định tuyến xem tenant thuộc gói nào, chọn `DataSource` tương ứng. Đoạn code dưới đây là phần thay đổi.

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

Trong `getConnection(tenantId)`, provider gọi `tenantDataSources.forTenant(tenantId).getConnection()`; với database riêng vẫn có thể đặt `app.tenant_id` và giữ RLS để code giống hệt nhau. Mọi database phải có cùng schema, nên migration (Flyway) phải chạy cho **từng** database khi deploy (mục 7). Với 20 database riêng, mỗi pool 10 kết nối, mỗi instance service mở tới 200 kết nối; nhân với số instance, đây là con số phải tính trước.

### 4.5 Truyền tenant sang thread khác và vào job nền

`TaskDecorator` chép tenant và MDC từ thread gọi sang thread thực thi, rồi dọn sau khi chạy. Spring Boot tự áp dụng bean `TaskDecorator` cho executor mặc định của `@Async`.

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

Job nền không có request, nên phải đặt tenant **tường minh** cho từng tenant nó xử lý. Đoạn code dưới đây là job gửi email nhắc giỏ hàng bị bỏ quên cho mọi cửa hàng.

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

Với Kafka, producer đặt tenant vào header của message; consumer đọc header, kiểm tra tenant tồn tại và đang hoạt động, rồi xử lý message bên trong `TenantContext.runAs(...)`. Không bao giờ lấy tenant từ nội dung message do client gửi lên mà không kiểm tra.

### 4.6 Khoá cache luôn có tenant

Cache là nơi rò rỉ phổ biến vì nó nằm ngoài database, không có RLS nào bảo vệ. Đoạn code dưới đây dùng một `KeyGenerator` thêm tenant vào mọi khoá, thay vì trông chờ từng `@Cacheable` nhớ thêm.

```java
@Bean("tenantKeyGenerator")
KeyGenerator tenantKeyGenerator() {
    return (target, method, params) ->
            TenantContext.require() + ":" + method.getName() + ":" + Arrays.deepToString(params);
}

@Cacheable(cacheNames = "store-settings", keyGenerator = "tenantKeyGenerator")
public StoreSettings settings() { /* ... */ }
```

`TenantContext.require()` ném lỗi nếu thiếu tenant, nên không thể vô tình tạo một khoá chung cho mọi tenant. Đặt `tenantKeyGenerator` làm mặc định qua `CachingConfigurer` để mọi cache dùng nó; cache thật sự dùng chung (danh mục tỉnh thành) khai báo riêng một cách tường minh.

### 4.7 Test cách ly như một yêu cầu bắt buộc

Cách ly giữa tenant phải được kiểm chứng tự động, không chỉ bằng review. Test dưới đây tạo dữ liệu cho hai tenant rồi xác nhận tenant B không đọc, không sửa được dữ liệu của A, kể cả qua native query.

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

Để test thật sự kiểm tra RLS, Testcontainers phải tạo role ứng dụng không phải owner (qua script khởi tạo) và ứng dụng phải kết nối bằng role đó. Trả 404 thay vì 403 khi truy cập dữ liệu tenant khác để không tiết lộ rằng id đó tồn tại.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây là nguyên nhân phổ biến nhất của rò rỉ dữ liệu giữa tenant và của sự cố hiệu năng trong hệ thống multi-tenant.

### 5.1 Tenant context không được dọn, thread mang tenant cũ

- **Triệu chứng:** thỉnh thoảng một cửa hàng thấy đơn của cửa hàng khác, hoặc đơn mới được ghi vào nhầm cửa hàng; không tái hiện được khi test.
- **Nguyên nhân:** đặt `TenantContext` mà không xoá trong `finally`; `TaskDecorator` chép context nhưng không dọn; exception làm bỏ qua bước dọn.
- **Cách phát hiện:** log có cả `tenant` trong MDC và tenant trong dữ liệu; cảnh báo khi hai giá trị khác nhau. Test chạy nhiều request của nhiều tenant xen kẽ trên ít thread.
- **Cách sửa:** chỉ đặt context qua API có dọn dẹp tự động (`runAs`, filter có `finally`); không cho đặt tuỳ ý (`set` có phạm vi package); RLS với `WITH CHECK` chặn ghi sang tenant khác ngay cả khi context sai so với dữ liệu.

:::pitfall Một lớp phòng thủ là không đủ
`@TenantId` không lọc native query, RLS không bảo vệ cache hay file, kiểm tra trong code phụ thuộc lập trình viên nhớ. Cách ly tenant cần ít nhất hai lớp độc lập ở tầng dữ liệu, cộng với test tự động chứng minh chúng hoạt động.
:::

### 5.2 Truy cập dữ liệu đi vòng qua lớp lọc

- **Triệu chứng:** báo cáo viết bằng native SQL hoặc `JdbcTemplate` trả dữ liệu của mọi tenant.
- **Nguyên nhân:** `@TenantId` chỉ áp dụng cho truy vấn qua Hibernate; `JdbcTemplate` dùng thẳng `DataSource`, không đi qua `MultiTenantConnectionProvider` nên không đặt biến phiên; nếu ứng dụng kết nối bằng role owner thì RLS cũng không có tác dụng.
- **Cách phát hiện:** test cách ly gọi mọi repository và query service; rà soát mọi chỗ dùng `JdbcTemplate`, `createNativeQuery`, `@Query(nativeQuery = true)`.
- **Cách sửa:** kết nối bằng role không phải owner, bật `FORCE ROW LEVEL SECURITY`; bọc `DataSource` chung để mọi kết nối (kể cả của `JdbcTemplate`) đều được đặt biến phiên theo tenant hiện tại; quy tắc review bắt buộc cho native query.

### 5.3 Ràng buộc và index thiếu `tenant_id`

- **Triệu chứng:** cửa hàng mới không tạo được sản phẩm vì "SKU đã tồn tại" dù họ chưa có sản phẩm nào; truy vấn của cửa hàng nhỏ chậm như cửa hàng lớn.
- **Nguyên nhân:** `unique(sku)` thay vì `unique(tenant_id, sku)`; index trên `created_at` mà không có `tenant_id` đứng đầu, nên database quét dữ liệu của mọi tenant.
- **Cách phát hiện:** rà soát schema: mọi ràng buộc duy nhất và index của bảng thuộc tenant đều phải có `tenant_id` đứng đầu; `EXPLAIN` truy vấn của tenant nhỏ.
- **Cách sửa:** sửa ràng buộc và index; thêm kiểm tra tự động trong CI quét schema tìm ràng buộc thiếu `tenant_id`.

### 5.4 Noisy neighbor

- **Triệu chứng:** mỗi tối 20 giờ, toàn bộ cửa hàng nhỏ chậm; trùng giờ một khách doanh nghiệp chạy xuất báo cáo.
- **Nguyên nhân:** tài nguyên dùng chung (pool kết nối, CPU database, thread) không có giới hạn theo tenant.
- **Cách phát hiện:** metric theo tenant cho số request, thời gian truy vấn, số kết nối đang dùng; slow query log có mã tenant (qua `application_name` hoặc comment SQL).
- **Cách sửa:** giới hạn tần suất và số việc đồng thời theo tenant; đưa tác vụ nặng vào hàng đợi có giới hạn theo tenant; chuyển tenant lớn sang database riêng (lợi ích chính của mô hình lai).

### 5.5 Migration chậm khi có nhiều schema hoặc database

- **Triệu chứng:** deploy mất hàng giờ vì Flyway chạy tuần tự cho 400 schema; một schema lỗi giữa chừng để hệ thống ở trạng thái nửa cũ nửa mới.
- **Nguyên nhân:** mô hình schema hoặc database riêng nhân số lần migration theo số tenant.
- **Cách phát hiện:** thời gian migration tăng tuyến tính theo số tenant; có schema ở phiên bản khác các schema còn lại.
- **Cách sửa:** migration tương thích ngược (expand/contract) để code mới chạy được với cả schema cũ và mới; chạy migration song song có giới hạn, theo dõi phiên bản từng tenant; giữ số silo nhỏ, phần lớn tenant ở bảng chung.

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

- Log: mọi dòng có `tenant` trong MDC, dạng JSON để lọc được.
- Metric: gắn tag `tenant` cho **mọi** tenant với vài nghìn tenant sẽ tạo hàng chục nghìn chuỗi thời gian và làm quá tải hệ thống metric. Thường chỉ gắn tag cho nhóm tenant (gói dịch vụ) và cho top N tenant lớn; chi tiết từng tenant lấy từ log hoặc bảng thống kê riêng.
- Database: đặt `application_name` hoặc comment SQL chứa tenant để slow query log và `pg_stat_activity` cho biết truy vấn chậm thuộc tenant nào.

**Giới hạn tài nguyên theo tenant:**

| Tài nguyên | Cơ chế | Ví dụ ngưỡng (minh hoạ) |
|---|---|---|
| Request API | Rate limit theo tenant ở gateway | Gói thường 50 request/giây |
| Tác vụ nặng (xuất báo cáo) | Hàng đợi, tối đa N việc đồng thời mỗi tenant | 2 việc đồng thời |
| Truy vấn | `statement_timeout` theo role hoặc theo loại tác vụ | 5 giây cho API, 5 phút cho báo cáo |
| Dung lượng | Hạn mức lưu trữ theo gói | Theo hợp đồng |

**Vòng đời tenant:**

- **Tạo tenant**: ghi vào thư mục tenant (bảng quản trị), tạo dữ liệu mặc định; với silo, tạo database, chạy migration, kiểm tra kết nối trước khi kích hoạt.
- **Chuyển gói** từ bảng chung sang database riêng: sao chép dữ liệu theo `tenant_id`, đối soát số lượng, chuyển định tuyến trong thư mục tenant ở thời điểm ít truy cập, giữ chế độ chỉ đọc trong lúc chuyển.
- **Xoá tenant**: xuất dữ liệu cho khách nếu hợp đồng yêu cầu, xoá trên mọi bảng, mọi kho (S3, cache, chỉ mục tìm kiếm, bản sao lưu theo chính sách lưu giữ); có checklist vì bảng chung rất dễ sót.

**Checklist cách ly trước mỗi bản phát hành:**

- Test cách ly tự động chạy cho mọi repository và endpoint có dữ liệu tenant.
- Ứng dụng kết nối bằng role không phải owner, không có `BYPASSRLS`; mọi bảng thuộc tenant có RLS bật và `FORCE`.
- Mọi ràng buộc duy nhất và index có `tenant_id` đứng đầu.
- Mọi cache dùng key generator có tenant; mọi message có header tenant được kiểm tra.
- Job nền đặt tenant tường minh cho từng tenant.

**Case study (kịch bản minh hoạ):** sau khi thêm cache cho trang cài đặt cửa hàng, một số chủ cửa hàng thấy logo và số điện thoại của cửa hàng khác trong vài phút. Nguyên nhân: `@Cacheable("store-settings")` không có `key`, nên khoá mặc định là rỗng (method không có tham số) và **mọi tenant dùng chung một mục cache**; database có RLS đầy đủ nhưng cache nằm ngoài database. Ứng phó: tắt cache bằng cờ cấu hình trong 10 phút, xoá toàn bộ cache, xác định danh sách tenant bị ảnh hưởng từ log truy cập (có `tenant` trong MDC), thông báo theo quy trình sự cố bảo mật. Sửa lâu dài: key generator có tenant làm mặc định cho mọi cache, `require()` ném lỗi khi thiếu tenant, và thêm vào test cách ly kịch bản "hai tenant gọi cùng endpoint có cache".

## 8. Góc phỏng vấn

Câu hỏi multi-tenancy là câu hỏi thiết kế điển hình ở vòng Senior: không có đáp án duy nhất, người phỏng vấn đánh giá cách bạn cân nhắc và độ sâu về cách ly.

:::interview "Thiết kế multi-tenant cho một SaaS: database riêng, schema riêng hay cột tenant_id?"
**Câu trả lời tốt:** Tôi hỏi trước về số tenant, độ chênh lệch kích thước giữa tenant, yêu cầu tuân thủ và khả năng sao lưu, xoá riêng. Database riêng cách ly tốt nhất, dễ sao lưu và xoá theo tenant, nhưng migration và pool kết nối nhân theo số tenant, chỉ hợp vài chục tenant. Schema riêng ở giữa, khó khi tới hàng trăm, hàng nghìn schema. Bảng chung với `tenant_id` rẻ và một lần migration, hợp hàng nghìn tenant nhỏ, nhưng cách ly dựa vào phần mềm nên cần nhiều lớp: `@TenantId` của Hibernate và RLS của PostgreSQL, ràng buộc và index có `tenant_id`. Thực tế tôi thường đề xuất mô hình lai: bảng chung cho gói thường, database riêng cho khách doanh nghiệp, cùng một bộ code nhờ `MultiTenantConnectionProvider` định tuyến theo tenant.

**Câu trả lời bị trừ điểm:** chọn ngay một mô hình mà không hỏi yêu cầu, hoặc "thêm `where tenant_id` vào mọi query là đủ".
:::

:::interview "Làm sao đảm bảo tenant A không bao giờ đọc được dữ liệu tenant B?"
**Câu trả lời tốt:** Nhiều lớp độc lập. Xác định tenant từ claim trong token đã ký, kiểm tra người dùng thuộc tenant đó, đặt vào context có dọn dẹp trong `finally`. Ở tầng dữ liệu: Hibernate `@TenantId` tự lọc và tự gán; PostgreSQL RLS với role ứng dụng không phải owner, `FORCE ROW LEVEL SECURITY`, biến phiên đặt khi lấy kết nối và xoá khi trả, nên quên điều kiện vẫn không thấy gì. Ngoài database: khoá cache có tenant, message có header tenant được kiểm tra, job nền đặt tenant tường minh cho từng tenant, `TaskDecorator` cho async. Trả 404 thay vì 403. Và test cách ly tự động cho mọi repository, chạy với role thật trên PostgreSQL thật.

**Câu trả lời bị trừ điểm:** chỉ dựa vào filter ở controller, hoặc không nghĩ tới cache, job nền và thread pool.
:::

## Key takeaways

- Chọn database riêng, schema riêng hay bảng chung theo số tenant, yêu cầu tuân thủ và vận hành; mô hình lai thường hợp lý nhất.
- Xác định tenant từ token đã ký, kiểm tra thành viên, đặt context có dọn dẹp; thiếu tenant thì phải thất bại, không được thấy tất cả.
- Bảng chung cần ít nhất hai lớp: `@TenantId` của Hibernate và RLS của PostgreSQL với role không phải owner, `FORCE`.
- `MultiTenantConnectionProvider` đặt biến phiên hoặc chọn database theo tenant; bước xoá khi trả kết nối là bắt buộc.
- Tenant phải đi theo mọi đường: async, job nền, Kafka, cache, log; ràng buộc duy nhất và index có `tenant_id` đứng đầu.
- Cách ly phải được chứng minh bằng test tự động; giới hạn tài nguyên theo tenant để tránh noisy neighbor.
