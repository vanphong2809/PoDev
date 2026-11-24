# Quy tắc phân quyền

**Xác thực:** chỉ email + mật khẩu (JWT + refresh token). Không OAuth/SSO.

**Phân quyền:** ma trận theo chức năng, sửa trên giao diện (Quản trị → **Phân quyền**). Thiết kế và lý do: [PERMISSION_MATRIX_PLAN.md](PERMISSION_MATRIX_PLAN.md); bản ma trận đã duyệt: [PERMISSION_MATRIX.xlsx](PERMISSION_MATRIX.xlsx).

## Khái niệm

| Khái niệm | Là gì | Nằm ở đâu |
|---|---|---|
| **Nhóm chức năng** | Một mục trên menu (Bộ câu hỏi, Quản trị hệ thống...) | Code: `security/PermissionGroup.java` |
| **Chức năng** | Một việc cụ thể, có mã cố định (`questions.answer`) | Code: `security/Permission.java` |
| **Vai trò** | Tập chức năng được bật | Database: `app_role`, `role_permission` |
| **Người dùng** | Mang đúng **một** vai trò | `app_user.role` (khoá ngoại tới `app_role`) |

Vai trò "vào được" một nhóm (mục menu hiện, route vào được) khi có **ít nhất một** chức năng trong nhóm.

## Vai trò

| Vai trò | Là ai | Sửa được không |
|---|---|---|
| **Super Admin** | Quản trị cao nhất. **Chỉ có đúng một**: tài khoản đăng ký bằng email `ADMIN_EMAIL` khi hệ thống chưa có Super Admin | Luôn đủ quyền, không sửa |
| **Admin** | Quản trị nội dung và người học | Sửa quyền được, không đổi tên/xoá |
| **Developer** | Người học tự đăng ký (mặc định) | Sửa quyền được, không đổi tên/xoá |
| **Khách** | Người chưa đăng nhập | Chỉ bật/tắt được chức năng dành cho khách (đọc bài, trắc nghiệm) |
| Vai trò tự tạo | Ví dụ "Biên tập viên" | Đổi tên, sửa quyền; xoá được khi không còn người dùng |

Quyền mặc định của từng vai trò: xem bảng trong [PERMISSION_MATRIX_PLAN.md](PERMISSION_MATRIX_PLAN.md) mục 4 và migration `V8__permissions.sql`. Theo bản đã duyệt: Developer **không** có Luyện tự luận với AI; Admin **không** nạp lại nội dung và **không** đặt lại lượt AI.

## Quy tắc an toàn (có test)

- Super Admin luôn đủ quyền; cột Super Admin trên ma trận bị khoá.
- **Chỉ một Super Admin:** không ai (kể cả Super Admin) gán được vai trò Super Admin; vai trò của Super Admin không đổi được; đăng ký bằng `ADMIN_EMAIL` chỉ nhận Super Admin khi chưa có Super Admin nào; không chép được quyền của Super Admin sang vai trò mới. Database chặn thêm bằng unique index (`V9__single_super_admin.sql`). Lúc khởi động, log cảnh báo nếu Super Admin không khớp `ADMIN_EMAIL`.
- Khách chỉ nhận được chức năng `guestAllowed`; mọi chức năng khác cần đăng nhập.
- Người không phải Super Admin chỉ cấp/thu được chức năng mà chính mình có, và không tự bỏ quyền quản lý phân quyền khỏi vai trò của mình.
- Sửa ma trận kèm `version` của vai trò: người khác đã sửa trước → 409, phải tải lại.
- **Ai được thao tác với ai** (`admin/AdminPolicy.java`):
  - Không ai tự khoá, tự đổi vai trò của chính mình.
  - Không ai thao tác được với tài khoản Super Admin (khoá, đặt lại lượt AI, đổi vai trò), kể cả chính Super Admin.
  - Người khác chỉ thao tác được với tài khoản (và chỉ gán vai trò) **không có chức năng nhạy cảm nào mà mình không có**. Chức năng nhạy cảm: khoá tài khoản, gán vai trò, sửa cài đặt AI, sửa phân quyền.
  - Không được hạ quyền hoặc khoá Super Admin cuối cùng còn hoạt động.
- Đổi vai trò, khoá tài khoản, sửa ma trận đều có hiệu lực trong vòng 30 giây: quyền mỗi request đọc từ database (cache 30 giây, xoá ngay khi sửa). Đổi vai trò/khoá còn thu hồi mọi phiên refresh của người đó.
- Tài khoản bị khoá: đăng nhập nhận 403 "Tài khoản đã bị khoá", token đang dùng nhận 401.
- Mọi thao tác quản trị (kể cả sửa ma trận, thêm/sửa/xoá vai trò) ghi vào `admin_audit_log`.

## Khi thêm tính năng mới

1. **Chọn hoặc thêm mã chức năng** trong `security/Permission.java` (thuộc nhóm nào, có nhạy cảm không, khách dùng được không). Thêm mã mới thì kèm một migration Flyway seed quyền mặc định cho các vai trò (Super Admin không cần).
2. **Backend:** gắn `@PreAuthorize("@perm.has('mã')")` lên **mọi** endpoint. Test `PermissionCatalogTest` sẽ báo lỗi nếu có endpoint thiếu mã, dùng mã không tồn tại, hoặc có mã không chặn endpoint nào. Endpoint khách được gọi thì thêm đường dẫn vào danh sách `permitAll` trong `SecurityConfig`; việc khách có được dùng hay không vẫn do vai trò Khách trong ma trận quyết định.
3. **Web:** thêm mã vào `P` trong `lib/permissions.ts`; bọc route bằng `<RequirePermission perm={P.X}>` (hoặc `group="..."`) trong `App.tsx`; ẩn nút/khối bằng `can(P.X)` từ `useAuth()`; gắn `group` cho mục menu trong `Layout.tsx`; tắt query khi thiếu quyền (`enabled: !!user && can(P.X)`).
4. **Kiểm tra:** khách gọi API cần đăng nhập → 401; người đã đăng nhập thiếu quyền → 403; route thiếu quyền trên web → trang đăng nhập (khách) hoặc trang 403.

## Xem hoạt động của người dùng

Quyền `admin.users.activity` (mặc định chỉ Super Admin có) mở trang Quản trị → Người dùng → bấm tên một người. Trang chỉ đọc, không ghi Nhật ký quản trị. Không ai xem được hoạt động của Super Admin; người khác chỉ xem được tài khoản không có quyền nhạy cảm nào mà mình không có (`AdminPolicy.canViewActivity`). Chi tiết: [USER_ACTIVITY_PLAN.md](USER_ACTIVITY_PLAN.md).

Mobile: chưa áp dụng ma trận (Q5 trong kế hoạch).
