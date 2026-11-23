package com.interviewvault.security;

import com.interviewvault.config.AppProperties;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Lúc khởi động, báo trong log nếu Super Admin duy nhất không khớp ADMIN_EMAIL hoặc chưa có (không tự sửa dữ liệu).
 * Việc chặn Super Admin thứ hai nằm ở AdminPolicy, AuthService và unique index V9.
 */
@Component
public class SuperAdminCheck {

    private static final Logger log = LoggerFactory.getLogger(SuperAdminCheck.class);

    private final JdbcTemplate jdbc;
    private final AppProperties props;

    public SuperAdminCheck(JdbcTemplate jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void check() {
        List<String> emails = jdbc.queryForList("select email from app_user where role = ?", String.class, RolePermissions.SUPER_ADMIN);
        String admin = props.auth().bootstrapAdminEmail();
        if (emails.isEmpty()) {
            log.warn("Chưa có Super Admin. Đăng ký bằng email đặt trong ADMIN_EMAIL để nhận vai trò này.");
        } else if (admin == null || admin.isBlank() || !emails.get(0).equalsIgnoreCase(admin.strip())) {
            log.warn("Super Admin hiện tại không khớp ADMIN_EMAIL. Hệ thống không tạo thêm Super Admin; kiểm tra lại cấu hình.");
        } else {
            log.info("Super Admin: 1 tài khoản, khớp ADMIN_EMAIL.");
        }
    }
}
