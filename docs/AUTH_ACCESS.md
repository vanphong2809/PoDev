# Quy tắc phân quyền

**Xác thực:** chỉ email + mật khẩu (JWT + refresh token). Không OAuth/SSO.

## 4 vai trò

| Vai trò | Là ai | Có được bằng cách nào |
|---|---|---|
| **Guest** (Khách) | Người chưa đăng nhập | — |
| **Developer** | Người học đã đăng ký | Mặc định khi tự đăng ký |
| **Admin** | Quản trị nội dung và người học | Super Admin cấp |
| **Super Admin** | Quản trị cao nhất | Email đặt ở `ADMIN_EMAIL` khi đăng ký, hoặc Super Admin khác cấp |

## Ma trận chức năng

✅ được · ❌ không · ⚠️ có giới hạn

| Chức năng | Super Admin | Admin | Developer | Guest |
|---|:-:|:-:|:-:|:-:|
| Xem bài viết, trang chủ đề, tìm kiếm, trắc nghiệm theo chủ đề | ✅ | ✅ | ✅ | ✅ |
| Học tập cá nhân: bộ câu hỏi, ôn tập SRS/flashcard, phỏng vấn thử, bài thi, Ôn tập với AI, dashboard, tiến độ, đã lưu, onboarding, cài đặt cá nhân | ✅ | ✅ | ✅ | ❌ |
| Nạp lại nội dung, xem trạng thái nội dung | ✅ | ✅ | ❌ | ❌ |
| Xử lý báo cáo "câu hỏi AI sai" | ✅ | ✅ | ❌ | ❌ |
| Xem danh sách người dùng, thống kê | ✅ | ✅ | ❌ | ❌ |
| Khoá/mở khoá, đặt lại lượt AI trong ngày | ✅ | ⚠️ chỉ tài khoản Developer | ❌ | ❌ |
| Gán/thu hồi Admin, Super Admin | ✅ | ❌ | ❌ | ❌ |
| Cài đặt AI (bật/tắt, hạn mức mặc định) | ✅ | ❌ (chỉ xem) | ❌ | ❌ |
| Nhật ký thao tác quản trị | ✅ tất cả | ⚠️ chỉ của mình | ❌ | ❌ |

**Quy tắc thêm** (cài trong `admin/AdminPolicy.java`, có test):
- Không ai tự khoá, tự đổi vai trò của chính mình.
- Không được hạ quyền hoặc khoá Super Admin cuối cùng còn hoạt động.
- Khoá hoặc đổi vai trò có hiệu lực **ngay**: quyền mỗi request đọc từ database (`config/DbBackedJwtConverter`, cache 30 giây, xoá cache khi đổi) và mọi phiên refresh của người đó bị thu hồi.
- Tài khoản bị khoá: đăng nhập nhận 403 "Tài khoản đã bị khoá", token đang dùng nhận 401.
- Mọi thao tác quản trị ghi vào `admin_audit_log`.

## Khi thêm tính năng mới: mặc định chặn khách, ở cả hai tầng

1. **Backend** — đừng thêm đường dẫn vào `permitAll()` ở `SecurityConfig`; `anyRequest().authenticated()` sẽ chặn khách.
   Chức năng quản trị đặt dưới `/api/admin/**` (chỉ Super Admin, Admin); việc chỉ Super Admin làm được thêm
   `@PreAuthorize("hasRole('SUPER_ADMIN')")`; quy tắc trên từng tài khoản đặt trong `AdminPolicy`.
   Nếu endpoint công khai trả lẫn dữ liệu bị chặn (như bài viết/tìm kiếm), chỉ trả phần đó khi `userId != null`.
2. **Web** — bọc route bằng `<RequireAuth>` (người đã đăng nhập) hoặc `<RequireStaff>` (khu Quản trị) trong `App.tsx`;
   mục menu cho khách chỉ khi nằm trong `GUEST_PATHS` (`Layout.tsx`); mục "Quản trị" chỉ hiện với `isStaff(role)` (`lib/roles.ts`).
3. **Kiểm tra** — gọi API không token phải trả 401; Developer gọi `/api/admin/**` phải trả 403; vào route bị chặn trên web khi chưa đăng nhập phải chuyển sang `/login`.

Mobile: chưa áp dụng quy tắc này.
