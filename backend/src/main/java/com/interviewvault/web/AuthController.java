package com.interviewvault.web;

import com.interviewvault.auth.AuthService;
import com.interviewvault.auth.AuthService.AuthResult;
import com.interviewvault.config.AppProperties;
import com.interviewvault.web.dto.AuthDtos.AuthResponse;
import com.interviewvault.web.dto.AuthDtos.LoginRequest;
import com.interviewvault.web.dto.AuthDtos.RefreshRequest;
import com.interviewvault.web.dto.AuthDtos.RegisterRequest;
import com.interviewvault.web.dto.AuthDtos.UserDto;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Web: refresh token nằm trong cookie HttpOnly (JS không đọc được → giảm rủi ro XSS đánh cắp).
 * Mobile (header X-Client-Type: mobile): refresh token trả trong body để lưu ở SecureStore.
 */
@RestController
@RequestMapping("/api")
public class AuthController {

    static final String REFRESH_COOKIE = "iv_refresh";
    static final String MOBILE = "mobile";

    private final AuthService auth;
    private final AppProperties props;

    public AuthController(AuthService auth, AppProperties props) {
        this.auth = auth;
        this.props = props;
    }

    @PostMapping("/auth/register")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest req,
                                                 @RequestHeader(value = "X-Client-Type", required = false) String client,
                                                 @RequestHeader(value = "User-Agent", required = false) String userAgent) {
        return respond(auth.register(req, client, userAgent), client, HttpStatus.CREATED);
    }

    @PostMapping("/auth/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest req,
                                              @RequestHeader(value = "X-Client-Type", required = false) String client,
                                              @RequestHeader(value = "User-Agent", required = false) String userAgent) {
        return respond(auth.login(req, client, userAgent), client, HttpStatus.OK);
    }

    @PostMapping("/auth/refresh")
    public ResponseEntity<AuthResponse> refresh(@RequestBody(required = false) RefreshRequest body,
                                                @CookieValue(name = REFRESH_COOKIE, required = false) String cookie,
                                                @RequestHeader(value = "X-Client-Type", required = false) String client) {
        String token = body != null && body.refreshToken() != null && !body.refreshToken().isBlank()
            ? body.refreshToken() : cookie;
        return respond(auth.refresh(token), client, HttpStatus.OK);
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<Void> logout(@RequestBody(required = false) RefreshRequest body,
                                       @CookieValue(name = REFRESH_COOKIE, required = false) String cookie) {
        String token = body != null && body.refreshToken() != null && !body.refreshToken().isBlank()
            ? body.refreshToken() : cookie;
        auth.logout(token);
        return ResponseEntity.noContent()
            .header(HttpHeaders.SET_COOKIE, refreshCookie("", 0).toString())
            .build();
    }

    @GetMapping("/me")
    public UserDto me(@AuthenticationPrincipal Jwt jwt) {
        return auth.me(CurrentUser.id(jwt));
    }

    // ---------------------------------------------------------------------

    private ResponseEntity<AuthResponse> respond(AuthResult r, String client, HttpStatus status) {
        boolean mobile = MOBILE.equalsIgnoreCase(client);
        AuthResponse body = new AuthResponse(r.accessToken(), "Bearer", r.expiresInSeconds(),
            mobile ? r.refreshToken() : null, r.user());
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (!mobile) {
            builder.header(HttpHeaders.SET_COOKIE,
                refreshCookie(r.refreshToken(), props.jwt().refreshTtl().toSeconds()).toString());
        }
        return builder.body(body);
    }

    private ResponseCookie refreshCookie(String value, long maxAgeSeconds) {
        return ResponseCookie.from(REFRESH_COOKIE, value)
            .httpOnly(true)
            .secure(props.auth().refreshCookieSecure())
            .sameSite("Lax")
            .path("/api/auth")
            .maxAge(maxAgeSeconds)
            .build();
    }
}
