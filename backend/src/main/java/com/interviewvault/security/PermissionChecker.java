package com.interviewvault.security;

import java.util.Set;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Bean {@code perm} dùng trong {@code @PreAuthorize("@perm.has('questions.view')")}.
 * Người đã đăng nhập: authority {@code PERM_<mã>} do {@link com.interviewvault.config.DbBackedJwtConverter} cấp.
 * Khách (chưa đăng nhập): quyền của vai trò GUEST, đọc lại mỗi lần (có cache) để chỉnh trên giao diện có hiệu lực ngay.
 */
@Component("perm")
public class PermissionChecker {

    public static final String AUTHORITY_PREFIX = "PERM_";

    private final RolePermissions roles;

    public PermissionChecker(RolePermissions roles) {
        this.roles = roles;
    }

    public boolean has(String code) {
        Permission p = Permission.of(code).orElseThrow(() -> new IllegalArgumentException("Mã quyền không tồn tại: " + code));
        return current().contains(p);
    }

    public boolean any(String... codes) {
        for (String c : codes) if (has(c)) return true;
        return false;
    }

    /** Quyền của người gọi request hiện tại (khách → quyền GUEST). */
    public Set<Permission> current() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!isSignedIn(auth)) return roles.guest();
        Set<Permission> out = java.util.EnumSet.noneOf(Permission.class);
        for (var a : auth.getAuthorities()) {
            String s = a.getAuthority();
            if (s.startsWith(AUTHORITY_PREFIX)) Permission.of(s.substring(AUTHORITY_PREFIX.length())).ifPresent(out::add);
        }
        return out;
    }

    public static boolean isSignedIn(Authentication auth) {
        return auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
    }
}
