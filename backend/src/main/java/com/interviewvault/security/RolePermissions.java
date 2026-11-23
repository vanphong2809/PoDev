package com.interviewvault.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Quyền của từng vai trò, đọc từ bảng role_permission (cache 30 giây, xoá ngay khi ma trận thay đổi).
 * Super Admin luôn có toàn bộ danh mục. Mã quyền trong database không còn trong code thì bị bỏ qua (có log).
 */
@Component
public class RolePermissions {

    public static final String SUPER_ADMIN = "SUPER_ADMIN";
    public static final String ADMIN = "ADMIN";
    public static final String DEVELOPER = "DEVELOPER";
    public static final String GUEST = "GUEST";

    private static final Logger log = LoggerFactory.getLogger(RolePermissions.class);
    private static final Duration TTL = Duration.ofSeconds(30);

    private record Snapshot(Map<String, Set<Permission>> byRole, Instant loadedAt) {}

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private volatile Snapshot snapshot;

    public RolePermissions(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Quyền của vai trò; vai trò không tồn tại → rỗng. */
    public Set<Permission> of(String roleCode) {
        if (SUPER_ADMIN.equals(roleCode)) return EnumSet.allOf(Permission.class);
        Set<Permission> p = load().byRole().get(roleCode);
        return p == null ? EnumSet.noneOf(Permission.class) : EnumSet.copyOf(p);
    }

    public Set<Permission> guest() {
        return of(GUEST);
    }

    public boolean has(String roleCode, Permission p) {
        return SUPER_ADMIN.equals(roleCode) || of(roleCode).contains(p);
    }

    /** Gọi sau khi sửa ma trận hoặc xoá/thêm vai trò. */
    public void evictAll() {
        snapshot = null;
    }

    private Snapshot load() {
        Instant now = clock.instant();
        Snapshot s = snapshot;
        if (s != null && s.loadedAt().plus(TTL).isAfter(now)) return s;
        Map<String, Set<Permission>> byRole = new HashMap<>();
        jdbc.query("select r.code, rp.permission_code from app_role r left join role_permission rp on rp.role_code = r.code", rs -> {
            String role = rs.getString(1);
            Set<Permission> set = byRole.computeIfAbsent(role, k -> EnumSet.noneOf(Permission.class));
            String code = rs.getString(2);
            if (code != null) {
                Permission.of(code).ifPresentOrElse(set::add,
                    () -> log.warn("Bỏ qua mã quyền không còn trong code: {} (vai trò {})", code, role));
            }
        });
        Snapshot fresh = new Snapshot(byRole, now);
        snapshot = fresh;
        return fresh;
    }
}
