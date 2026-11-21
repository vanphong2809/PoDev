package com.interviewvault.web.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class AuthDtos {

    private AuthDtos() {}

    public record RegisterRequest(
        @NotBlank @Email @Size(max = 255) String email,
        @NotBlank @Size(min = 8, max = 72) String password,
        @NotBlank @Size(max = 100) String displayName) {}

    public record LoginRequest(@NotBlank @Email String email, @NotBlank String password) {}

    /** Web gửi refresh token qua cookie HttpOnly nên body có thể rỗng; mobile gửi trong body. */
    public record RefreshRequest(String refreshToken) {}

    public record UserDto(String id, String email, String displayName, String role) {}

    /** refreshToken chỉ có giá trị khi client là mobile (header X-Client-Type: mobile); web nhận qua cookie. */
    public record AuthResponse(
        String accessToken, String tokenType, long expiresIn, String refreshToken, UserDto user) {}
}
