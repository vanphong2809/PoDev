---
id: art-authorization-models
slug: authorization-models
title: "Mô hình phân quyền: RBAC, ABAC, ReBAC, chống IDOR và cô lập tenant"
summary: "Phân quyền cho backend: thành phần của một quyết định, RBAC, ABAC, ReBAC, kiểm tra quyền trên từng đối tượng để chống IDOR, cô lập dữ liệu nhiều tenant bằng Hibernate @TenantId và row-level security của PostgreSQL."
topic: security
subtopic: "Core"
level: intermediate
readTimeMin: 25
tags: [authorization, rbac, abac, rebac, idor, multi-tenant, row-level-security, spring-security]
updatedAt: 2026-11-13
relatedQuestions: [q-security-21, q-security-22]
relatedArticles: [security-fundamentals, spring-security-architecture, owasp-injection-ssrf, spring-multi-tenancy]
---

Xác thực trả lời "bạn là ai" và thường được làm một lần cho cả ứng dụng. Phân quyền trả lời "bạn được làm gì với cái này", và phải được trả lời ở mỗi endpoint, với mỗi đối tượng. Không ngạc nhiên khi lỗi phân quyền, đặc biệt là IDOR (đổi id trong URL để đọc dữ liệu người khác), đứng đầu danh sách OWASP API Security nhiều năm liền. Bài này đi qua các mô hình phân quyền, cách chọn, và cách cài đặt để lỗi khó xảy ra ngay từ cấu trúc code.

## 1. Tổng quan: phân quyền là gì và tại sao khó

Mục này trả lời: một quyết định phân quyền cần những gì, vì sao chỉ có vai trò là không đủ, và hệ thống nhiều tenant thêm khó khăn gì.

### 1.1 Vấn đề cần giải quyết

**ShopNow** cho phép mỗi người bán có cửa hàng riêng, với nhiều nhân viên. Các lỗi phân quyền trong năm đầu:

- Nhân viên của cửa hàng A gọi `GET /api/seller/orders/7001` với id đơn của cửa hàng B và đọc được địa chỉ khách hàng: endpoint chỉ kiểm tra "có vai trò SELLER_STAFF".
- Một báo cáo doanh thu quên điều kiện `seller_id` trong một truy vấn tổng hợp; người bán thấy số liệu của cả sàn.
- Để đáp ứng yêu cầu "nhân viên hỗ trợ được hoàn tiền tới 5 triệu, trưởng nhóm tới 50 triệu, chỉ trong giờ làm việc", đội tạo ra hơn 30 vai trò (`SUPPORT_5M`, `SUPPORT_50M_DAYTIME`...), không ai còn nắm được ai có quyền gì.
- Cache Redis lưu danh sách sản phẩm với khoá `products:page:1`, không có id cửa hàng; người bán A thấy sản phẩm của người bán B trong vài phút.

### 1.2 Phân quyền là gì

**Phân quyền** (*authorization*) là quyết định **cho phép hay từ chối** một **chủ thể** thực hiện một **hành động** trên một **tài nguyên**, trong một **ngữ cảnh**:

- Chủ thể: nhân viên 501 của cửa hàng A, có vai trò `SELLER_STAFF`.
- Hành động: `order:read`.
- Tài nguyên: đơn 7001, thuộc cửa hàng B.
- Ngữ cảnh: thời điểm, địa chỉ IP, mức xác thực (đã qua MFA chưa).

Hình dung thẻ phòng khách sạn. Thẻ của khách mở **đúng phòng** của họ và chỉ **trong thời gian lưu trú**. Thẻ nhân viên dọn phòng mở mọi phòng của **tầng được phân công** và chỉ **trong ca làm**. Thẻ quản lý mở mọi phòng. Vai trò (khách, nhân viên, quản lý) chỉ là một phần; quyết định còn phụ thuộc phòng nào, tầng nào, giờ nào.

### 1.3 Dùng để làm gì

- **Bảo vệ dữ liệu của từng người**: khách chỉ thấy đơn của mình.
- **Cô lập giữa các tổ chức** (tenant): cửa hàng không thấy dữ liệu của nhau.
- **Giới hạn thao tác nhạy cảm**: hoàn tiền, đổi giá, xuất dữ liệu theo hạn mức và điều kiện.
- **Tuân thủ**: chứng minh được ai có quyền gì, và quyền được cấp theo nguyên tắc tối thiểu.

### 1.4 Vì sao vai trò thôi là không đủ

Vai trò trả lời câu hỏi theo **chức năng**: "nhân viên cửa hàng được xem đơn hàng". Nó không trả lời câu hỏi theo **dữ liệu**: "đơn **này** có thuộc cửa hàng của nhân viên **này** không". Câu hỏi thứ hai phụ thuộc vào dữ liệu trong database, nên không cấu hình được một lần ở gateway hay trong `authorizeHttpRequests`. Hầu hết lỗi phân quyền nghiêm trọng nằm ở câu hỏi thứ hai.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Nền tảng bảo mật](security-fundamentals), [Kiến trúc Spring Security](spring-security-architecture).

- **Mục 2**: thuật ngữ.
- **Mục 3**: các thành phần của một quyết định; RBAC; ABAC và điểm quyết định chính sách; ReBAC; kiểm tra trên từng đối tượng và IDOR; cô lập nhiều tenant.
- **Mục 4**: mô hình quyền của ShopNow, kiểm tra thành viên cửa hàng, chính sách hoàn tiền theo thuộc tính, cô lập tenant bằng Hibernate và PostgreSQL, ma trận kiểm thử.
- **Mục 5–6**: các bẫy; so sánh.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **RBAC** | Phân quyền theo vai trò | `SELLER_ADMIN` có `product:write` |
| **ABAC** | Phân quyền theo thuộc tính của chủ thể, tài nguyên, ngữ cảnh | Hoàn tiền nếu số tiền ≤ hạn mức của người dùng |
| **ReBAC** | Phân quyền theo quan hệ giữa các đối tượng | Thành viên của cửa hàng sở hữu sản phẩm |
| **Permission** | Một hành động trên một loại tài nguyên | `order:refund` |
| **IDOR / BOLA** | Truy cập đối tượng của người khác bằng cách đổi id | `/orders/7002` |
| **Tenant** | Một tổ chức khách hàng có dữ liệu tách biệt | Một cửa hàng |
| **PEP** | Điểm thực thi chính sách: chặn hoặc cho qua | Filter, `@PreAuthorize` |
| **PDP** | Điểm quyết định chính sách: tính kết quả | Bean chính sách, OPA |
| **PIP** | Nguồn thông tin cho quyết định | Database, dịch vụ người dùng |
| **Row-level security** | Database tự lọc dòng theo chính sách | `CREATE POLICY` của PostgreSQL |

**Mô hình tư duy:** mỗi quyết định phân quyền là một hàm `allow(chủ thể, hành động, tài nguyên, ngữ cảnh)`. Các mô hình chỉ khác nhau ở **thông tin nào** được đưa vào hàm và **ai** lưu thông tin đó. Lỗi xảy ra khi hàm được gọi thiếu tham số "tài nguyên", tức chỉ kiểm tra chủ thể và hành động.

## 3. Cơ chế hoạt động

Mục này đi qua cấu trúc của một quyết định phân quyền, ba mô hình phổ biến, rồi tới hai chỗ hay sai nhất: kiểm tra trên đối tượng và cô lập tenant.

### 3.1 Các thành phần của một quyết định

Kiến trúc tham chiếu (từ chuẩn XACML) tách bốn vai trò, giúp nhìn rõ code phân quyền nên đặt ở đâu:

1. **PEP** (*Policy Enforcement Point*): nơi request bị chặn lại để hỏi quyết định. Trong Spring: `AuthorizationFilter`, interceptor của `@PreAuthorize`, hoặc điều kiện trong truy vấn.
2. **PDP** (*Policy Decision Point*): nơi tính "cho phép hay không" từ chính sách và dữ liệu. Có thể là một bean Java, một thư viện chính sách, hay một dịch vụ riêng (OPA, OpenFGA).
3. **PIP** (*Policy Information Point*): nơi lấy thêm dữ liệu cần cho quyết định: cửa hàng của đơn hàng, hạn mức của nhân viên.
4. **PAP** (*Policy Administration Point*): nơi quản trị chính sách và gán vai trò.

Tách PEP khỏi PDP có lợi: logic quyền nằm một chỗ, test được bằng unit test, và thay đổi chính sách không phải sửa mọi controller.

Hệ quả thực tế: tránh rải `if (user.getRole().equals("ADMIN"))` khắp service. Đặt logic quyết định vào bean chính sách (PDP), và để controller hay service chỉ gọi nó (PEP).

### 3.2 RBAC: phân quyền theo vai trò

**RBAC** gán **quyền** (permission) cho **vai trò**, rồi gán vai trò cho người dùng:

```text
Người dùng 501 ──► SELLER_STAFF ──► order:read, order:ship, product:read
Người dùng 502 ──► SELLER_ADMIN ──► (mọi quyền của SELLER_STAFF) + product:write, staff:manage
```

Các điểm của cơ chế:

1. **Kiểm tra theo permission, không theo tên vai trò** trong code: `hasAuthority("order:refund")` thay vì `hasRole("SUPPORT_LEAD")`. Đổi vai trò nào có quyền gì chỉ cần sửa dữ liệu, không sửa code.
2. **Phân cấp vai trò**: `SELLER_ADMIN` bao gồm `SELLER_STAFF`. Spring Security có `RoleHierarchy` để khai báo, tránh lặp quyền.
3. **Vai trò theo phạm vi**: "SELLER_ADMIN **của cửa hàng A**" khác "SELLER_ADMIN của cửa hàng B". RBAC thuần không có khái niệm phạm vi; nếu thêm bằng cách tạo vai trò `SELLER_ADMIN_STORE_A`, số vai trò bùng nổ.

**Bùng nổ vai trò** (*role explosion*) là dấu hiệu RBAC đang bị ép làm việc của ABAC: mỗi điều kiện mới (hạn mức, giờ làm, khu vực) nhân số vai trò lên, như sự cố thứ ba ở mục 1.1.

Hệ quả thực tế: RBAC tốt cho câu hỏi "chức năng nào được dùng". Phạm vi (cửa hàng nào) và điều kiện (bao nhiêu, khi nào) cần cơ chế khác bổ sung.

### 3.3 ABAC: phân quyền theo thuộc tính

**ABAC** quyết định bằng **quy tắc trên thuộc tính** của chủ thể, tài nguyên và ngữ cảnh. Chính sách hoàn tiền của ShopNow:

```text
CHO PHÉP order:refund NẾU
    chủ_thể.có_quyền("order:refund")
    VÀ tài_nguyên.trạng_thái ∈ {DELIVERED, RETURNED}
    VÀ số_tiền ≤ chủ_thể.hạn_mức_hoàn_tiền          (5 triệu hoặc 50 triệu)
    VÀ ngữ_cảnh.giờ ∈ [08:00, 22:00] HOẶC chủ_thể.vai_trò = SUPPORT_LEAD
    VÀ ngữ_cảnh.đã_xác_thực_MFA_trong_15_phút
```

Một chính sách thay cho hàng chục vai trò. Luồng quyết định:

```flow
title: Quyết định hoàn tiền theo thuộc tính: điểm thực thi gọi điểm quyết định
actors: RefundController, RefundPolicy, OrderRepository, StaffDirectory
RefundController -> RefundPolicy: canRefund(nhân viên 501, đơn 7001, 3.200.000đ) | @PreAuthorize là điểm thực thi; bean chính sách là điểm quyết định.
RefundPolicy -> RefundPolicy: có authority order:refund? có | Phần RBAC: chức năng được phép.
RefundPolicy -> OrderRepository: trạng thái và cửa hàng của đơn 7001 | Thuộc tính của tài nguyên.
OrderRepository --> RefundPolicy: DELIVERED, cửa hàng 12
RefundPolicy -> StaffDirectory: hạn mức và nhóm phụ trách của nhân viên 501 | Thuộc tính của chủ thể.
StaffDirectory --> RefundPolicy: hạn mức 5.000.000đ, phụ trách cửa hàng 10 đến 20
RefundPolicy -> RefundPolicy: 3,2 triệu ≤ 5 triệu, 14:05 trong giờ làm, MFA 6 phút trước | Thuộc tính của ngữ cảnh.
RefundPolicy --> RefundController: cho phép, ghi lý do vào nhật ký kiểm toán | Từ chối thì trả lý do cụ thể cho log, không cho client.
```

Ở quy mô lớn, chính sách có thể viết bằng ngôn ngữ riêng và chạy ở một engine riêng: **OPA** với ngôn ngữ Rego, **Cedar** (của AWS), cho phép đội bảo mật quản lý chính sách tách khỏi code và kiểm thử chính sách độc lập. Cái giá là thêm một thành phần phải vận hành và một lời gọi mạng (thường chạy OPA cạnh ứng dụng để độ trễ dưới mili-giây).

Hệ quả thực tế: ABAC linh hoạt nhưng khó trả lời câu hỏi ngược "ai có thể hoàn tiền đơn 7001?", vì phải đánh giá chính sách cho mọi người dùng. Dùng ABAC cho điều kiện; giữ RBAC cho việc gán chức năng.

### 3.4 ReBAC: phân quyền theo quan hệ

**ReBAC** biểu diễn quyền như **đồ thị quan hệ** giữa các đối tượng. Mô hình được biết đến qua hệ thống Zanzibar của Google (dùng cho Drive, YouTube), và các cài đặt mở như OpenFGA, SpiceDB:

```text
cửa_hàng:12#thành_viên@người_dùng:501
cửa_hàng:12#quản_trị@người_dùng:502
sản_phẩm:9001#cửa_hàng@cửa_hàng:12
đơn_hàng:7001#cửa_hàng@cửa_hàng:12

Quy tắc: người dùng được "xem" đơn_hàng nếu là thành_viên của cửa_hàng của đơn_hàng đó
Câu hỏi: người_dùng:501 có quyền xem đơn_hàng:7001?  → đi theo cạnh: 7001 → cửa_hàng 12 → thành viên 501 → CÓ
```

Ưu điểm: diễn đạt tự nhiên các cấu trúc lồng nhau (tổ chức, nhóm, thư mục, chia sẻ), trả lời được cả câu hỏi ngược ("người dùng 501 xem được những đơn nào"). Nhược điểm: dữ liệu quan hệ phải được đồng bộ từ database nghiệp vụ sang kho quan hệ; đây là một hệ thống phân tán thực sự, với các vấn đề nhất quán của nó.

Hệ quả thực tế: với ShopNow, quan hệ "nhân viên thuộc cửa hàng" và "đơn thuộc cửa hàng" đã có sẵn trong database, nên kiểm tra quan hệ được viết thẳng trong truy vấn (mục 4.2). ReBAC với hệ thống riêng đáng cân nhắc khi có chia sẻ linh hoạt giữa người dùng (chia sẻ tài liệu, nhóm lồng nhau nhiều cấp).

### 3.5 Kiểm tra trên từng đối tượng và IDOR

**IDOR** (*Insecure Direct Object Reference*, OWASP gọi là BOLA: *Broken Object Level Authorization*) xảy ra khi API nhận id đối tượng từ client và trả về hoặc sửa đối tượng đó mà không kiểm tra chủ thể có quyền với **chính đối tượng đó**.

```flow
title: Nhân viên cửa hàng A đọc đơn của cửa hàng B: kiểm tra quan hệ trong truy vấn chặn lại
actors: Nhân viên cửa hàng 12, OrderController, PostgreSQL
Nhân viên cửa hàng 12 -> OrderController: GET /api/seller/orders/7002 | Đơn 7002 thuộc cửa hàng 15; id được đoán hoặc lấy từ nơi khác.
OrderController -> OrderController: authorizeHttpRequests: có SELLER_STAFF | Quyền theo chức năng: qua. Đây là chỗ code cũ dừng lại.
OrderController -> PostgreSQL: SELECT ... FROM orders o JOIN store_members m ON m.store_id = o.store_id WHERE o.id = 7002 AND m.user_id = 501 | Quyền theo đối tượng nằm ngay trong truy vấn.
PostgreSQL --> OrderController: 0 dòng
OrderController --> Nhân viên cửa hàng 12: 404 Not Found | Không xác nhận đơn 7002 có tồn tại.
note: Ghi log sự kiện truy cập bị từ chối; nhiều lần liên tiếp với id tăng dần là dấu hiệu dò quét
```

Các biến thể hay bị bỏ sót:

1. **Tài nguyên lồng nhau**: `PUT /api/stores/12/products/9050` phải kiểm tra người dùng thuộc cửa hàng 12 **và** sản phẩm 9050 thuộc cửa hàng 12. Chỉ kiểm tra cửa hàng thì sửa được sản phẩm của cửa hàng khác bằng cách giữ nguyên số 12 trong URL.
2. **Id trong body**: `POST /api/orders` với `addressId`, `voucherId` thuộc người khác.
3. **Thao tác hàng loạt**: `POST /api/orders/export` với danh sách id; mỗi id đều phải được kiểm tra, hoặc truy vấn lọc theo quyền.
4. **Endpoint phụ**: tải hoá đơn PDF, ảnh đính kèm, lịch sử thay đổi, thường được viết sau và quên kiểm tra.
5. **Id khó đoán không phải là phân quyền**: dùng UUID thay số tăng dần làm việc dò quét khó hơn, nhưng id vẫn lộ qua email, log, liên kết chia sẻ. UUID là lớp phụ, không thay kiểm tra.

Hệ quả thực tế: quy tắc là **mọi truy vấn lấy đối tượng theo id từ client phải mang điều kiện quyền**, và trả 404 khi không có quyền với tài nguyên của người khác.

### 3.6 Cô lập dữ liệu nhiều tenant

Với hệ thống nhiều tenant, IDOR giữa các tenant là sự cố nghiêm trọng nhất. Ba mô hình lưu trữ:

| Mô hình | Cách cô lập | Ưu | Nhược |
|---|---|---|---|
| Database riêng mỗi tenant | Kết nối khác nhau | Cô lập mạnh nhất, sao lưu riêng | Đắt, khó vận hành với hàng nghìn tenant |
| Schema riêng mỗi tenant | `search_path` theo tenant | Cô lập khá, chung một database | Migration nhân theo số schema |
| Bảng chung, cột `tenant_id` | Điều kiện `WHERE tenant_id = ?` | Rẻ, đơn giản, phổ biến nhất | Một truy vấn quên điều kiện là rò rỉ |

Với mô hình bảng chung (ShopNow dùng, `store_id` là tenant), các lớp bảo vệ xếp chồng:

1. **Tenant id lấy từ danh tính đã xác thực**, không từ header hay tham số do client gửi.
2. **Ứng dụng tự thêm điều kiện tenant** vào mọi truy vấn: Hibernate 6 có annotation `@TenantId` trên thuộc tính của entity; Hibernate tự thêm điều kiện vào truy vấn và tự gán giá trị khi lưu, dựa trên `CurrentTenantIdentifierResolver`.
3. **Database tự lọc** bằng **row-level security** của PostgreSQL: chính sách `USING (store_id = current_setting('app.store_id')::bigint)`; dù ứng dụng quên điều kiện (truy vấn native, báo cáo viết tay), database chỉ trả dòng của tenant hiện tại.
4. **Mọi kho dữ liệu phụ cũng có tenant**: khoá cache, tên file trong object storage, chỉ mục tìm kiếm, topic hay khoá message.
5. **Công việc nền** (job, consumer) không có request: phải đặt tenant tường minh cho từng đơn vị công việc.

Hệ quả thực tế: sự cố thứ hai và thứ tư ở mục 1.1 đều là "một chỗ quên tenant". Thiết kế sao cho **quên là không thể** (Hibernate tự thêm điều kiện, database tự lọc) thay vì dựa vào việc mọi người luôn nhớ.

## 4. Sử dụng trong thực tế

Phần này cài đặt phân quyền cho phần người bán của ShopNow: mô hình quyền, kiểm tra thành viên cửa hàng, chính sách hoàn tiền, cô lập tenant hai lớp, và ma trận kiểm thử.

### 4.1 Mô hình quyền của ShopNow

| Vai trò | Quyền (authority) | Phạm vi |
|---|---|---|
| `CUSTOMER` | `order:read:own`, `order:create` | Dữ liệu của chính khách |
| `SELLER_STAFF` | `order:read`, `order:ship`, `product:read` | Cửa hàng mà họ là thành viên |
| `SELLER_ADMIN` | Quyền của `SELLER_STAFF` + `product:write`, `staff:manage` | Cửa hàng mà họ là quản trị |
| `SUPPORT` | `order:read`, `order:refund` | Mọi cửa hàng, hạn mức hoàn tiền theo hồ sơ |
| `SUPPORT_LEAD` | Quyền của `SUPPORT` | Hạn mức cao hơn, không giới hạn giờ |

```java
@Bean
static RoleHierarchy roleHierarchy() {
    return RoleHierarchyImpl.fromHierarchy("""
            ROLE_SELLER_ADMIN > ROLE_SELLER_STAFF
            ROLE_SUPPORT_LEAD > ROLE_SUPPORT
            """);
}

@Bean
static MethodSecurityExpressionHandler methodSecurityExpressionHandler(RoleHierarchy hierarchy) {
    DefaultMethodSecurityExpressionHandler handler = new DefaultMethodSecurityExpressionHandler();
    handler.setRoleHierarchy(hierarchy);
    return handler;
}
```

Các điểm quyết định:

1. **Vai trò mang chức năng, phạm vi nằm ở dữ liệu**: không có vai trò `SELLER_ADMIN_STORE_12`; việc người dùng là quản trị của cửa hàng nào nằm trong bảng `store_members(store_id, user_id, role)`.
2. **`RoleHierarchyImpl.fromHierarchy`** (Spring Security 6.3+) thay cho cách khai báo chuỗi cũ; method khai báo `static` để bean được tạo sớm, trước các bean cấu hình method security.
3. **Hạn mức hoàn tiền là thuộc tính** trong hồ sơ nhân viên, không phải vai trò.

### 4.2 Kiểm tra thành viên cửa hàng ở truy vấn và bean chính sách

```java
public interface SellerOrderRepository extends JpaRepository<Order, Long> {
    @Query("""
           select o from Order o
           where o.id = :orderId
             and exists (select 1 from StoreMember m where m.storeId = o.storeId and m.userId = :userId)
           """)
    Optional<Order> findVisibleToMember(@Param("orderId") long orderId, @Param("userId") long userId);
}

@Component("storeAccess")
public class StoreAccess {
    private final StoreMemberRepository members;

    public boolean isMember(Authentication auth, long storeId) {
        return members.existsByStoreIdAndUserId(storeId, userId(auth));
    }

    public boolean isAdmin(Authentication auth, long storeId) {
        return members.existsByStoreIdAndUserIdAndRole(storeId, userId(auth), StoreRole.ADMIN);
    }

    private long userId(Authentication auth) { return Long.parseLong(auth.getName()); }
}

@RestController
@RequestMapping("/api/stores/{storeId}/products")
public class StoreProductController {
    private final ProductRepository products;

    @PutMapping("/{productId}")
    @PreAuthorize("@storeAccess.isAdmin(authentication, #storeId)")
    public ProductView update(@PathVariable long storeId, @PathVariable long productId,
                              @Valid @RequestBody UpdateProductRequest req) {
        Product p = products.findByIdAndStoreId(productId, storeId)          // sản phẩm phải thuộc đúng cửa hàng
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        p.apply(req);
        return ProductView.from(p);
    }
}
```

Các điểm quyết định:

1. **Hai kiểm tra cho tài nguyên lồng nhau**: `@PreAuthorize` kiểm tra quan hệ người dùng với cửa hàng; `findByIdAndStoreId` kiểm tra sản phẩm thuộc cửa hàng. Thiếu cái thứ hai là lỗi ở mục 3.5, biến thể 1.
2. **Truy vấn đọc đơn tự mang điều kiện thành viên**: không đọc đơn ra rồi mới so sánh.
3. **Đặt `@PreAuthorize` trên controller** ở đây vì quyết định chỉ dựa vào tham số đường dẫn; logic nằm trong bean `storeAccess`, test được độc lập.

### 4.3 Chính sách hoàn tiền theo thuộc tính

```java
@Component("refundPolicy")
public class RefundPolicy {
    private static final LocalTime OPEN = LocalTime.of(8, 0), CLOSE = LocalTime.of(22, 0);
    private final OrderRepository orders;
    private final StaffProfileRepository staff;
    private final Clock clock;
    private final AuditLog audit;

    public boolean canRefund(Authentication auth, long orderId, BigDecimal amount) {
        if (!hasAuthority(auth, "order:refund")) return deny(auth, orderId, "missing_permission");
        Order order = orders.findById(orderId).orElse(null);
        if (order == null || !EnumSet.of(DELIVERED, RETURNED).contains(order.getStatus())) {
            return deny(auth, orderId, "order_state");
        }
        StaffProfile profile = staff.findByUserId(Long.parseLong(auth.getName())).orElseThrow();
        if (amount.compareTo(profile.getRefundLimit()) > 0) return deny(auth, orderId, "over_limit");
        boolean lead = hasAuthority(auth, "ROLE_SUPPORT_LEAD");
        LocalTime now = LocalTime.now(clock);
        if (!lead && (now.isBefore(OPEN) || now.isAfter(CLOSE))) return deny(auth, orderId, "outside_hours");
        if (!recentMfa(auth, Duration.ofMinutes(15))) return deny(auth, orderId, "mfa_required");
        audit.allowed(auth.getName(), "order:refund", orderId, amount);
        return true;
    }

    private boolean deny(Authentication auth, long orderId, String reason) {
        audit.denied(auth.getName(), "order:refund", orderId, reason);
        return false;
    }
    // hasAuthority, recentMfa: rút gọn (đọc authorities và claim auth_time của token)
}

@PostMapping("/api/support/orders/{orderId}/refunds")
@PreAuthorize("@refundPolicy.canRefund(authentication, #orderId, #req.amount())")
public RefundView refund(@PathVariable long orderId, @Valid @RequestBody RefundRequest req) { /* ... */ }
```

Các điểm quyết định:

1. **Một bean thay cho hàng chục vai trò**: thay đổi hạn mức là sửa hồ sơ nhân viên; thay đổi giờ làm là sửa một hằng số có test.
2. **`Clock` được tiêm vào** để test được điều kiện giờ làm việc mà không phụ thuộc giờ máy.
3. **Lý do từ chối ghi vào nhật ký kiểm toán**, không trả cho client (client chỉ nhận 403); đội hỗ trợ tra nhật ký khi nhân viên hỏi vì sao bị từ chối.
4. **MFA gần đây** đọc từ claim `auth_time` hoặc `amr` của token (bài [OpenID Connect](oidc-sso)); đây là thuộc tính ngữ cảnh mà RBAC không biểu diễn được.

### 4.4 Cô lập tenant hai lớp: Hibernate @TenantId và row-level security

Lớp ứng dụng với Hibernate 6:

```java
@Entity
public class Product {
    @Id @GeneratedValue Long id;
    @TenantId Long storeId;               // Hibernate tự thêm "where store_id = ?" và tự gán khi lưu
    String name;
    BigDecimal price;
}

@Component
public class StoreTenantResolver implements CurrentTenantIdentifierResolver<Long> {
    @Override
    public Long resolveCurrentTenantIdentifier() {
        return CurrentStore.get();        // đặt bởi filter sau khi xác thực, từ danh tính, không từ header
    }
    @Override
    public boolean validateExistingCurrentSessions() { return true; }
}

@Bean
HibernatePropertiesCustomizer tenantResolver(StoreTenantResolver resolver) {
    return props -> props.put(AvailableSettings.MULTI_TENANT_IDENTIFIER_RESOLVER, resolver);
}
```

Lớp database với PostgreSQL:

```sql
ALTER TABLE products ENABLE ROW LEVEL SECURITY;
ALTER TABLE products FORCE ROW LEVEL SECURITY;           -- áp dụng cả cho chủ sở hữu bảng
CREATE POLICY store_isolation ON products
    USING (store_id = current_setting('app.store_id', true)::bigint)
    WITH CHECK (store_id = current_setting('app.store_id', true)::bigint);
```

```java
@Aspect
@Component
@Order(Ordered.LOWEST_PRECEDENCE)                         // chạy bên trong transaction đã mở
public class StoreRlsAspect {
    private final JdbcTemplate jdbc;

    @Before("@within(org.springframework.stereotype.Service) && @annotation(org.springframework.transaction.annotation.Transactional)")
    public void bindStore() {
        Long store = CurrentStore.get();
        if (store == null) throw new AccessDeniedException("Chưa xác định cửa hàng");
        jdbc.queryForObject("select set_config('app.store_id', ?, true)", String.class, store.toString());
    }
}
```

Các điểm quyết định:

1. **`@TenantId`** làm truy vấn JPQL và Criteria tự có điều kiện cửa hàng; người viết code không thể quên. Nó **không** áp dụng cho truy vấn SQL native; đó là lý do cần lớp thứ hai.
2. **`set_config(..., true)`** đặt giá trị **trong phạm vi transaction**: khi transaction kết thúc, giá trị mất, connection trả về pool không mang tenant của request trước. Đặt ngoài transaction (`false`) là lỗi nguy hiểm với connection pool.
3. **`current_setting('app.store_id', true)`** trả `NULL` thay vì lỗi khi chưa đặt; `store_id = NULL` không khớp dòng nào, nên quên đặt tenant cho ra **kết quả rỗng**, không phải dữ liệu của mọi tenant.
4. **`FORCE ROW LEVEL SECURITY`** và tài khoản ứng dụng không phải superuser (superuser và role có `BYPASSRLS` bỏ qua mọi chính sách).
5. **Aspect là phần rút gọn**: điểm cắt chỉ bắt method `@Transactional` trực tiếp trên bean `@Service`; bản đầy đủ dùng `TransactionSynchronization` hoặc bọc `DataSource` để đặt giá trị mỗi khi bắt đầu transaction.

Kiểm chứng: test tích hợp với Testcontainers PostgreSQL, tạo dữ liệu cho hai cửa hàng, chạy một truy vấn native **không có** điều kiện `store_id` trong ngữ cảnh cửa hàng 12, kỳ vọng chỉ nhận dòng của cửa hàng 12.

### 4.5 Ma trận kiểm thử phân quyền

Lỗi phân quyền ít khi bị phát hiện bằng test chức năng, vì test chức năng thường chạy bằng người dùng **có** quyền. ShopNow viết test theo ma trận (người dùng × endpoint × đối tượng):

```java
@SpringBootTest
@AutoConfigureMockMvc
class SellerAuthorizationMatrixTest {
    @Autowired MockMvc mvc;

    static Stream<Arguments> cases() {
        return Stream.of(
            // người gọi, đường dẫn, mã mong đợi
            Arguments.of("staff-store12",  "/api/seller/orders/7001", 200),   // đơn của cửa hàng 12
            Arguments.of("staff-store12",  "/api/seller/orders/7002", 404),   // đơn của cửa hàng 15
            Arguments.of("staff-store15",  "/api/seller/orders/7001", 404),
            Arguments.of("customer-42",    "/api/seller/orders/7001", 403),   // sai vai trò
            Arguments.of("anonymous",      "/api/seller/orders/7001", 401));
    }

    @ParameterizedTest
    @MethodSource("cases")
    void matrix(String caller, String path, int expected) throws Exception {
        mvc.perform(get(path).with(TestUsers.as(caller))).andExpect(status().is(expected));
    }
}
```

Các điểm quyết định:

1. **Mỗi endpoint có id đối tượng** có ít nhất một dòng "người dùng khác tenant, mong đợi 404".
2. **`TestUsers.as(caller)`** trả `RequestPostProcessor` (`jwt()` với `sub` và authorities tương ứng, hoặc `anonymous()`), dữ liệu cửa hàng và thành viên được nạp từ script SQL cố định.
3. **Thêm endpoint mới là thêm dòng vào ma trận**: quy tắc review: pull request thêm endpoint nhận id mà không có dòng ma trận thì chưa được duyệt.

## 5. Bẫy thường gặp và sự cố

### 5.1 Chỉ kiểm tra vai trò

- **Triệu chứng:** đổi id trong URL đọc được dữ liệu của tenant khác.
- **Nguyên nhân:** kiểm tra chức năng mà không kiểm tra đối tượng.
- **Cách phát hiện:** ma trận kiểm thử với người dùng khác tenant; công cụ quét IDOR.
- **Cách sửa:** điều kiện quan hệ trong truy vấn, trả 404.

### 5.2 Tenant id lấy từ client

- **Triệu chứng:** sửa header `X-Store-Id` là đổi được cửa hàng.
- **Cách sửa:** tenant lấy từ danh tính; nếu người dùng thuộc nhiều cửa hàng, kiểm tra quan hệ thành viên với cửa hàng được chọn.

### 5.3 Kho dữ liệu phụ thiếu tenant

- **Triệu chứng:** cache, file xuất, chỉ mục tìm kiếm trả dữ liệu của tenant khác.
- **Cách sửa:** tenant trong khoá cache, đường dẫn file, và bộ lọc tìm kiếm; test cho từng kho.

### 5.4 Bùng nổ vai trò

- **Triệu chứng:** hàng chục vai trò khác nhau một chi tiết; không ai biết ai có quyền gì.
- **Cách sửa:** permission cho chức năng, quan hệ cho phạm vi, chính sách thuộc tính cho điều kiện.

:::pitfall Kiểm tra quyền ở giao diện
Ẩn nút "Hoàn tiền" với nhân viên không có quyền chỉ là trải nghiệm. Mọi request có thể được gửi thẳng bằng `curl`; quyết định phân quyền phải nằm ở server, cho từng request.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Mô hình | Mạnh ở | Yếu ở | Chọn khi |
|---|---|---|---|
| RBAC | Đơn giản, dễ kiểm toán "ai có vai trò gì" | Phạm vi và điều kiện làm bùng nổ vai trò | Quyền theo chức năng |
| ABAC | Điều kiện linh hoạt (hạn mức, giờ, MFA) | Khó trả lời "ai có thể làm X" | Thao tác nhạy cảm có điều kiện |
| ReBAC | Cấu trúc lồng nhau, chia sẻ, câu hỏi ngược | Đồng bộ dữ liệu quan hệ, thêm hệ thống | Chia sẻ linh hoạt, tổ chức nhiều cấp |

| Cô lập tenant | Rủi ro rò rỉ | Chi phí |
|---|---|---|
| Database riêng | Thấp nhất | Cao |
| Schema riêng | Thấp | Trung bình, migration nhiều |
| Bảng chung + `@TenantId` + RLS | Thấp nếu đủ hai lớp | Thấp |
| Bảng chung, điều kiện viết tay | Cao | Thấp |

Phần lớn hệ thống kết hợp: RBAC cho chức năng, quan hệ trong truy vấn cho phạm vi, một vài chính sách ABAC cho thao tác nhạy cảm. Engine chính sách riêng (OPA, OpenFGA) chỉ đáng khi số chính sách và số service cần chia sẻ chúng đủ lớn.

## 7. Góc phỏng vấn

:::interview "RBAC, ABAC, ReBAC khác nhau thế nào? IDOR là gì và chống ra sao?"
RBAC gán quyền cho vai trò, vai trò cho người dùng; đơn giản nhưng phạm vi và điều kiện làm bùng nổ vai trò. ABAC quyết định bằng quy tắc trên thuộc tính của chủ thể, tài nguyên, ngữ cảnh (hạn mức, giờ, MFA); linh hoạt nhưng khó trả lời "ai có thể làm X". ReBAC dùng đồ thị quan hệ (Zanzibar, OpenFGA), hợp cấu trúc lồng nhau và chia sẻ. IDOR là truy cập đối tượng của người khác bằng cách đổi id vì chỉ kiểm tra vai trò; chống bằng điều kiện sở hữu hoặc quan hệ ngay trong truy vấn, kiểm tra cả tài nguyên lồng nhau và id trong body, trả 404, ma trận kiểm thử với người dùng khác tenant; UUID chỉ là lớp phụ.
:::

:::interview "Cô lập dữ liệu giữa các tenant trong hệ thống nhiều khách hàng thế nào?"
Chọn mô hình: database riêng, schema riêng, hoặc bảng chung có cột tenant (rẻ nhất, phổ biến nhất, rủi ro nhất). Với bảng chung: tenant lấy từ danh tính đã xác thực; ứng dụng tự thêm điều kiện (Hibernate 6 `@TenantId`); database tự lọc bằng row-level security của PostgreSQL với `set_config` trong phạm vi transaction và `FORCE ROW LEVEL SECURITY`; tenant có mặt trong khoá cache, đường dẫn file, chỉ mục tìm kiếm, message; job nền đặt tenant tường minh; test chéo tenant cho mọi endpoint.
:::

## Key takeaways

- Quyết định phân quyền cần chủ thể, hành động, tài nguyên và ngữ cảnh; lỗi xảy ra khi thiếu "tài nguyên".
- RBAC cho chức năng, quan hệ trong dữ liệu cho phạm vi, ABAC cho điều kiện; tránh bùng nổ vai trò.
- Chống IDOR bằng điều kiện quyền ngay trong truy vấn, kiểm tra cả tài nguyên lồng nhau, trả 404.
- Đặt logic quyết định trong bean chính sách có tên, test được, ghi lý do vào nhật ký kiểm toán.
- Cô lập tenant hai lớp: Hibernate `@TenantId` ở ứng dụng và row-level security ở database; tenant có mặt ở mọi kho phụ.
