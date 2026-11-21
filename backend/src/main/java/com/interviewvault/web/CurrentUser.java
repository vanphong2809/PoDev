package com.interviewvault.web;

import com.interviewvault.common.ApiException;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/** Lấy id người dùng từ JWT (claim `sub`). */
final class CurrentUser {

    private CurrentUser() {}

    /** Cho endpoint công khai có thể kèm trạng thái cá nhân: null nếu chưa đăng nhập. */
    static UUID idOrNull(Jwt jwt) {
        return jwt == null ? null : UUID.fromString(jwt.getSubject());
    }

    static UUID id(Jwt jwt) {
        if (jwt == null) {
            throw ApiException.unauthorized("Cần đăng nhập");
        }
        return UUID.fromString(jwt.getSubject());
    }
}
