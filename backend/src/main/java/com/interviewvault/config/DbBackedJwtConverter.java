package com.interviewvault.config;

import java.util.List;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Đổi JWT thành Authentication với quyền lấy từ database: tài khoản bị khoá hoặc đã bị xoá → 401,
 * vai trò hiện tại → authority {@code ROLE_<vai trò>}.
 */
public class DbBackedJwtConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final UserAccessCache access;

    public DbBackedJwtConverter(UserAccessCache access) {
        this.access = access;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        UUID id;
        try {
            id = UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new BadCredentialsException("Token không hợp lệ");
        }
        UserAccessCache.Access a = access.get(id).orElseThrow(() -> new BadCredentialsException("Tài khoản không tồn tại"));
        if (a.locked()) throw new LockedException("Tài khoản đã bị khoá");
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_" + a.role())), jwt.getSubject());
    }
}
