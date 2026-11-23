# Kế hoạch: ma trận phân quyền theo chức năng

Trạng thái: **đã duyệt (2026-11-24) và đã code.** Ma trận đã duyệt: [PERMISSION_MATRIX.xlsx](PERMISSION_MATRIX.xlsx); quy tắc dùng hằng ngày: [AUTH_ACCESS.md](AUTH_ACCESS.md).

**Khác với bản đề xuất khi code:**
- Danh mục nhóm và chức năng chỉ nằm trong code (`security/Permission.java`, `PermissionGroup.java`), không có bảng `permission_group`/`permission`: tránh khai báo hai nơi. Database chỉ lưu vai trò (`app_role`, tránh từ khoá `role`) và mã quyền được bật (`role_permission`).
- Ma trận đã duyệt khác mặc định ở mục 4: Developer **không** có `tutor.chat`, `tutor.report`; Admin **không** có `admin.content.reload`, `admin.users.quota`.
- "Tự đánh giá mức nắm" gộp vào `review.run` (cùng gọi `/review/**`).
Thiết kế giao diện (Subframe, canvas "Web – Quản trị"):
- `Web/Admin/Phân quyền`: màn hình ma trận
- `Web/Admin/Phân quyền – Hộp thoại`: hộp thoại "Thêm vai trò" và "Xem lại thay đổi"

## 1. Bài toán

Hiện tại quyền được **viết cứng trong code**:

- Có 3 vai trò cố định: `SUPER_ADMIN`, `ADMIN`, `DEVELOPER` (Java enum, ràng buộc CHECK trong DB). Khách là người chưa đăng nhập.
- Backend chỉ có 3 kiểu kiểm tra: đã đăng nhập (`authenticated()`), là nhân viên (`/api/admin/**` cho SA + Admin), là Super Admin (`@PreAuthorize("hasRole('SUPER_ADMIN')")`).
- Web ẩn hoặc hiện menu theo `isStaff(role)` và `GUEST_PATHS`.

Muốn đổi quyền thì phải sửa code rồi deploy lại.

**Mục tiêu:** Super Admin tự cấu hình trên giao diện. Ví dụ: người dùng có **vai trò A** được vào **nhóm chức năng B** (một mục trên menu), và trong nhóm đó chỉ được làm **chức năng C, D, E**.

## 2. Khái niệm

| Khái niệm | Là gì | Ví dụ |
|---|---|---|
| **Nhóm chức năng** | Một mục trên menu | "Bộ câu hỏi phỏng vấn", "Quản trị hệ thống" |
| **Chức năng** | Một việc cụ thể trong nhóm, có mã cố định | `questions.answer`: xem đáp án mẫu |
| **Vai trò** | Tập các chức năng được bật | Admin, Developer, Biên tập viên (tự tạo) |
| **Người dùng** | Mang **đúng 1 vai trò** | an@… → Admin |

**Quy tắc nhóm:** một vai trò "được vào nhóm" khi có **ít nhất 1 chức năng** trong nhóm đó. Không lưu quyền nhóm riêng, mà suy ra từ các chức năng, nên không bao giờ có trạng thái vô lý kiểu "vào được nhóm nhưng không làm được gì" hay ngược lại. Trên giao diện:

- Ô của nhóm có 3 trạng thái: đủ, một phần (dấu gạch), không có.
- Tích ô nhóm thì bật hết chức năng trong nhóm; bỏ tích thì tắt hết.
- Không có chức năng nào trong nhóm thì mục menu bị ẩn và route bị chặn.

**Danh mục chức năng do code định nghĩa, không cho tạo trên giao diện.** Mỗi mã chức năng phải gắn với một điểm kiểm tra trong backend; một mã tạo ra trên giao diện sẽ không bảo vệ được gì. Giao diện chỉ quyết định vai trò nào có mã nào.

## 3. Ràng buộc an toàn

1. **Super Admin luôn đủ quyền và không sửa được.** Cột SA trong ma trận bị khoá. Vì vậy không thể tự khoá mình ra khỏi hệ thống.
2. **Khách là một cột riêng.** Chỉ bật được các chức năng có cờ `guestAllowed` (đọc bài viết, tìm kiếm, làm trắc nghiệm). Các ô còn lại hiện "—". Đây là quy tắc trong [AUTH_ACCESS.md](AUTH_ACCESS.md): tính năng mới mặc định chặn khách.
3. **Chức năng nhạy cảm** (khoá tài khoản, gán vai trò, sửa cài đặt AI, sửa phân quyền) có nhãn đỏ, và hộp thoại "Xem lại thay đổi" nhắc lại khi có thay đổi ở các chức năng này.
4. **Quy tắc trên từng tài khoản vẫn nằm ở `AdminPolicy`:** không tự khoá mình, không khoá Super Admin cuối cùng. Ma trận chỉ quyết định *được làm việc gì*, còn `AdminPolicy` quyết định *được làm việc đó với ai*. Quy tắc cũ "Admin chỉ khoá được Developer" đổi thành: **chỉ thao tác được lên người có vai trò không có chức năng nhạy cảm nào mà mình không có**, và không ai ngoài Super Admin thao tác được lên Super Admin. Xem câu hỏi Q3.
5. **Có hiệu lực trong 30 giây:** dùng cơ chế cache 30 giây sẵn có (`UserAccessCache`), và xoá cache ngay khi lưu.
6. **Mọi thay đổi ghi vào Nhật ký** (`admin_audit_log`), kèm danh sách mã được thêm hoặc bỏ.
7. **Tránh hai người cùng sửa đè nhau:** mỗi vai trò có số `version`. Lưu với `version` cũ thì nhận lỗi 409 "Ma trận đã thay đổi, tải lại".
8. **Không xoá vai trò hệ thống** (SA, Admin, Developer, Khách) và không xoá vai trò còn người dùng.

## 4. Danh mục chức năng (bản đầu)

Mặc định được seed sao cho **hành vi giống hệt hiện tại**. Chuyển sang ma trận không làm ai mất hay được thêm quyền.

Ký hiệu cột: SA = Super Admin, AD = Admin, DEV = Developer, KH = Khách. ✅ = bật, ❌ = tắt, — = khách không dùng được.

| Nhóm (menu) | Mã | Chức năng | API chặn | SA | AD | DEV | KH |
|---|---|---|---|:-:|:-:|:-:|:-:|
| Trang chủ | `dashboard.view` | Xem trang chủ cá nhân | `GET /me/dashboard` | ✅ | ✅ | ✅ | — |
| | `dashboard.goal` | Đặt mục tiêu, ghi thời gian học | `PUT /me/goals`, `POST /me/study-time` | ✅ | ✅ | ✅ | — |
| Bài viết chuyên sâu | `articles.read` | Xem danh sách, đọc bài, tìm kiếm | `GET /articles*`, `/topics*`, `/search` | ✅ | ✅ | ✅ | ✅ |
| | `articles.track` | Đánh dấu đã đọc, lưu tiến độ đọc | `POST /articles/*/read`, `PUT /articles/*/progress` | ✅ | ✅ | ✅ | — |
| | `articles.save` | Lưu bài viết | `PUT/DELETE /me/bookmarks/article/*` | ✅ | ✅ | ✅ | — |
| Bộ câu hỏi phỏng vấn | `questions.view` | Xem danh sách và nội dung câu hỏi | `GET /questions*` | ✅ | ✅ | ✅ | — |
| | `questions.answer` | Xem đáp án mẫu | Bỏ trường đáp án trong `GET /questions/{id}` | ✅ | ✅ | ✅ | — |
| | `questions.save` | Lưu câu hỏi | `PUT/DELETE /me/bookmarks/question/*` | ✅ | ✅ | ✅ | — |
| Trắc nghiệm theo chủ đề | `quiz.take` | Làm trắc nghiệm | `GET /quizzes` | ✅ | ✅ | ✅ | ✅ |
| Đề thi tổng hợp | `exams.view` | Xem đề và lịch sử làm bài | `GET /exams`, `GET /exam-attempts*` | ✅ | ✅ | ✅ | — |
| | `exams.take` | Làm và nộp bài thi | `POST /exams/*/attempts`, `PUT/POST /exam-attempts/*` | ✅ | ✅ | ✅ | — |
| Phỏng vấn thử | `mock.run` | Tạo, làm, xem kết quả phỏng vấn thử | `/mock/**` | ✅ | ✅ | ✅ | — |
| Luyện tự luận với AI | `tutor.chat` | Trò chuyện với AI | `/tutor/sessions/**`, `GET /tutor/quota` | ✅ | ✅ | ✅ | — |
| | `tutor.report` | Báo cáo câu hỏi AI sai | `POST /tutor/questions/*/report` | ✅ | ✅ | ✅ | — |
| Ôn thẻ đến hạn | `review.run` | Ôn thẻ, tự đánh giá mức nắm (SRS) | `/review/**` | ✅ | ✅ | ✅ | — |
| Tiến độ | `progress.view` | Xem tiến độ học | `GET /me/progress` | ✅ | ✅ | ✅ | — |
| Đã lưu | `saved.view` | Xem mục đã lưu | `GET /me/bookmarks` | ✅ | ✅ | ✅ | — |
| Quản trị hệ thống | `admin.overview` | Xem tổng quan, thống kê, trạng thái nội dung | `GET /admin/stats`, `GET /admin/content` | ✅ | ✅ | ❌ | — |
| | `admin.content.reload` | Nạp lại nội dung | `POST /admin/content/reload` | ✅ | ✅ | ❌ | — |
| | `admin.users.view` | Xem danh sách người dùng | `GET /admin/users` | ✅ | ✅ | ❌ | — |
| | `admin.users.lock` ⚠️ | Khoá và mở khoá tài khoản | `POST /admin/users/*/lock\|unlock` | ✅ | ✅ | ❌ | — |
| | `admin.users.quota` | Đặt lại lượt AI trong ngày | `POST /admin/users/*/reset-ai-quota` | ✅ | ✅ | ❌ | — |
| | `admin.users.role` ⚠️ | Gán vai trò cho người dùng | `PUT /admin/users/*/role` | ✅ | ❌ | ❌ | — |
| | `admin.reports.resolve` | Xem và xử lý báo cáo câu hỏi AI | `GET /admin/tutor-reports`, `POST …/resolve` | ✅ | ✅ | ❌ | — |
| | `admin.ai.view` | Xem cài đặt AI | `GET /admin/settings/ai` | ✅ | ✅ | ❌ | — |
| | `admin.ai.edit` ⚠️ | Sửa cài đặt AI | `PUT /admin/settings/ai` | ✅ | ❌ | ❌ | — |
| | `admin.audit.own` | Xem nhật ký của chính mình | `GET /admin/audit` (lọc theo mình) | ✅ | ✅ | ❌ | — |
| | `admin.audit.all` | Xem nhật ký của mọi người | `GET /admin/audit` (không lọc) | ✅ | ❌ | ❌ | — |
| | `admin.roles.view` | Xem ma trận phân quyền | `GET /admin/permission-matrix` | ✅ | ✅ | ❌ | — |
| | `admin.roles.manage` ⚠️ | Sửa ma trận, thêm/sửa/xoá vai trò | `PUT/POST/DELETE /admin/roles/**` | ✅ | ❌ | ❌ | — |

⚠️ = nhạy cảm. "Cài đặt" (giao diện sáng/tối, tài khoản) không phải nhóm phân quyền: ai đã đăng nhập cũng có.

Một số điểm nằm ngoài cách làm hiện nay:

- `questions.answer` làm thay đổi dữ liệu API trả về: thiếu quyền thì backend bỏ trường đáp án, giống cách đang ẩn dữ liệu với khách (`ContentQueryService`).
- `articles.read` và `quiz.take` là cách duy nhất để chặn cả khách (tắt ở cột Khách thì các API công khai cũng trả 401).
- Ma trận trong Subframe dùng mã `questions.grade` cho "Tự đánh giá mức nắm". Trong bảng này, việc đó gộp vào `review.run` vì cả hai cùng gọi `/review/**`. Khi code sẽ sửa Subframe cho khớp.

## 5. Dữ liệu (Flyway `V8__permissions.sql`)

```
permission_group  code PK, name, menu_path, sort_order
permission        code PK, group_code FK, name, description, sensitive, guest_allowed, sort_order
role              code PK, name, description, is_system, version, created_at, updated_at
role_permission   role_code FK, permission_code FK, PK(role_code, permission_code)
app_user.role     giữ cột cũ, bỏ CHECK, thêm FK → role.code
```

- Seed: 4 vai trò hệ thống (`SUPER_ADMIN`, `ADMIN`, `DEVELOPER`, `GUEST`), các nhóm và chức năng ở mục 4, cùng `role_permission` theo đúng ma trận mặc định.
- Super Admin **không** có dòng trong `role_permission`: code luôn cho SA đủ quyền, để không bao giờ lệch.
- Danh mục có 2 nơi khai báo, dùng chung mã: Java enum `Permission` (để code tham chiếu) và bảng `permission` (để giao diện đọc). Lúc khởi động, backend kiểm tra hai bên khớp nhau; lệch thì dừng hẳn, giống kiểu lỗi nạp content.
- `Role` chuyển từ enum sang dữ liệu. Các chỗ đang dùng `Role.isStaff()` đổi thành kiểm tra quyền.

## 6. Backend

1. **Nạp quyền:** `UserAccessCache` trả thêm danh sách mã chức năng của vai trò. `DbBackedJwtConverter` cấp authority `PERM_<mã>` (và giữ `ROLE_<vai trò>`). Người chưa đăng nhập nhận quyền của vai trò `GUEST`.
2. **Chặn từng API:** thêm `@PreAuthorize("hasAuthority('PERM_questions.view')")` trên từng endpoint theo cột "API chặn" ở mục 4. `SecurityConfig` chỉ còn ba việc: các đường `permitAll` cho auth/health, cho khách gọi các API công khai, và mặc định `authenticated()`.
3. **API mới:**
   - `GET /api/me/permissions`: mã chức năng của mình, để web dựng menu.
   - `GET /api/admin/permission-matrix`: nhóm, chức năng, vai trò, ô bật/tắt, số người mỗi vai trò, `version`.
   - `PUT /api/admin/roles/{code}/permissions` với `{ version, add: [...], remove: [...] }`: chỉ gửi phần thay đổi; trả 409 nếu `version` cũ.
   - `POST /api/admin/roles` (tên, mô tả, sao chép từ vai trò), `PATCH /api/admin/roles/{code}`, `DELETE /api/admin/roles/{code}`.
   - `PUT /api/admin/users/{id}/role` nhận mọi vai trò (không còn giới hạn ở 3 giá trị enum).
4. **Kiểm thử:**
   - Test so ma trận seed với hành vi hiện tại: chạy lại các test phân quyền đang có (401 khi chưa đăng nhập, 403 khi Developer gọi admin).
   - Test mỗi endpoint có đúng một mã quyền.
   - Test các ràng buộc ở mục 3 (SA không sửa được, `version` cũ trả 409, không xoá vai trò còn người dùng).

## 7. Web

1. `AuthContext` nạp `/api/me/permissions` sau khi đăng nhập; thêm `can(code)` và `canGroup(group)`.
2. Menu (`Layout.tsx`) dựng từ danh mục nhóm, lọc theo `canGroup`. Bỏ `GUEST_PATHS`, `isStaff` và mảng menu riêng cho khách.
3. Route: `RequireAuth`/`RequireStaff` đổi thành `RequirePermission code="…"`. Thiếu quyền thì hiện trang "Bạn không có quyền vào mục này" (chưa đăng nhập thì chuyển sang `/login`).
4. Nút bấm trong trang ẩn theo chức năng, ví dụ nút "Khoá" ẩn khi thiếu `admin.users.lock`. Tab Quản trị chỉ hiện tab nào có ít nhất 1 quyền.
5. Tab mới **Phân quyền** theo thiết kế:
   - Thanh công cụ: tìm theo tên hoặc mã chức năng, "Quản lý vai trò", "Thêm vai trò".
   - Bảng: hàng là nhóm (thu/mở được) và các chức năng con; cột là vai trò; ô có 3 trạng thái.
   - Ô vừa đổi được tô vàng; thanh vàng phía trên ghi số thay đổi chưa lưu, có nút "Huỷ thay đổi" và "Xem lại và lưu".
   - Hộp thoại "Xem lại" liệt kê các quyền Thêm/Bỏ và nói rõ ảnh hưởng tới menu.
   - Người chỉ có `admin.roles.view` thấy ma trận nhưng không tích được ô nào.
6. Tab Người dùng: ô chọn vai trò lấy danh sách vai trò từ API.

## 8. Các bước triển khai

| Bước | Nội dung | Kết quả kiểm tra được |
|---|---|---|
| 1 | Flyway V8 và seed; enum `Permission`; kiểm tra lúc khởi động | Chạy migration trên bản sao dữ liệu, hành vi không đổi, test cũ vẫn qua |
| 2 | Backend nạp quyền và `@PreAuthorize` theo mã | Toàn bộ test phân quyền cũ qua; thêm test cho từng endpoint |
| 3 | API ma trận và vai trò, kèm nhật ký và 409 | Test ràng buộc ở mục 3 |
| 4 | Web: `can()`, menu, route, nút | Đăng nhập từng vai trò, menu đúng ma trận |
| 5 | Web: tab Phân quyền và hai hộp thoại, theo Subframe | So với thiết kế ở viewport 1440 |
| 6 | Cập nhật `AUTH_ACCESS.md`, `API.md`; deploy | Bước 1 có migration, nên **chụp lại database trước** (`pg_dump`) rồi mới deploy |

Mỗi bước là một commit riêng. Bước 1–2 không đổi gì người dùng thấy, có thể dừng an toàn sau mỗi bước.

## 9. Câu hỏi cần anh/chị chốt

- **Q1. Một người dùng một vai trò hay nhiều vai trò?** Đề xuất: **một**, đúng như ví dụ "user có role A". Nhiều vai trò thì quyền là hợp của các vai trò; làm được nhưng giao diện và việc kiểm tra phức tạp hơn.
- **Q2. Có cho tạo vai trò tuỳ chỉnh (như "Biên tập viên") không?** Đề xuất: **có**; thiết kế đã có hộp thoại "Thêm vai trò".
- **Q3. Quy tắc thay cho "Admin chỉ khoá được Developer"?** Đề xuất ở mục 3.4: chỉ thao tác được lên người không có quyền nhạy cảm nào mà mình không có; Super Admin chỉ Super Admin khác thao tác được.
- **Q4. Cột Khách có cho sửa trên giao diện không?** Đề xuất: **có, nhưng chỉ trong các chức năng `guestAllowed`**. Muốn mở thêm cho khách thì phải sửa code (đúng quy tắc hiện tại).
- **Q5. Ứng dụng mobile** có làm cùng lúc không? Đề xuất: **chưa**. Mobile hiện chưa áp dụng phân quyền (ghi trong `AUTH_ACCESS.md`); làm sau khi web ổn định.
