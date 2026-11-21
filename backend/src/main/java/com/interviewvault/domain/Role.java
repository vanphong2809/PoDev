package com.interviewvault.domain;

import java.util.Arrays;
import java.util.Optional;

/**
 * Vai trò người dùng (docs/AUTH_ACCESS.md). Khách = chưa đăng nhập, không có bản ghi.
 * DEVELOPER là người học đã đăng ký (mặc định khi tự đăng ký).
 */
public enum Role {
    SUPER_ADMIN("Super Admin"),
    ADMIN("Admin"),
    DEVELOPER("Developer");

    private final String displayName;

    Role(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    /** Có vào được khu Quản trị không. */
    public boolean isStaff() {
        return this == SUPER_ADMIN || this == ADMIN;
    }

    public static Optional<Role> parse(String s) {
        return s == null ? Optional.empty() : Arrays.stream(values()).filter(r -> r.name().equalsIgnoreCase(s.trim())).findFirst();
    }
}
