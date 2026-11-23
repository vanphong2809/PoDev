-- Hệ thống chỉ có đúng MỘT Super Admin (tài khoản đăng ký bằng ADMIN_EMAIL). Code đã chặn gán vai trò Super Admin;
-- index này chặn luôn ở tầng database (kể cả sửa tay bằng SQL): thêm Super Admin thứ hai sẽ lỗi unique.
create unique index ux_app_user_single_super_admin on app_user (role) where role = 'SUPER_ADMIN';
