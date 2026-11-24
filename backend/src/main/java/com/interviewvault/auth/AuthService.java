package com.interviewvault.auth;

import com.interviewvault.common.ApiException;
import com.interviewvault.config.AppProperties;
import com.interviewvault.domain.AppUser;
import com.interviewvault.domain.RefreshToken;
import com.interviewvault.activity.LoginHistory;
import com.interviewvault.security.RolePermissions;
import com.interviewvault.repo.RefreshTokenRepository;
import com.interviewvault.repo.UserRepository;
import com.interviewvault.web.dto.AuthDtos.LoginRequest;
import com.interviewvault.web.dto.AuthDtos.RegisterRequest;
import com.interviewvault.web.dto.AuthDtos.UserDto;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Đăng ký / đăng nhập / làm mới token.
 * Access token: JWT HS256 sống ngắn. Refresh token: opaque ngẫu nhiên, lưu SHA-256, xoay vòng mỗi lần dùng;
 * dùng lại token đã thu hồi (dấu hiệu bị đánh cắp) sẽ thu hồi cả "họ" token.
 */
@Service
public class AuthService {

    public record AuthResult(String accessToken, long expiresInSeconds, String refreshToken, UserDto user) {}

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder encoder;
    private final JwtEncoder jwtEncoder;
    private final AppProperties props;
    private final Clock clock;
    private final LoginHistory loginHistory;
    private final SecureRandom random = new SecureRandom();
    /** Băm giả để thời gian phản hồi khi email không tồn tại gần giống khi sai mật khẩu. */
    private final String dummyHash;

    public AuthService(UserRepository users, RefreshTokenRepository refreshTokens, PasswordEncoder encoder,
                       JwtEncoder jwtEncoder, AppProperties props, Clock clock, LoginHistory loginHistory) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.encoder = encoder;
        this.jwtEncoder = jwtEncoder;
        this.props = props;
        this.clock = clock;
        this.loginHistory = loginHistory;
        this.dummyHash = encoder.encode("dummy-password-for-timing");
    }

    @Transactional
    public AuthResult register(RegisterRequest req, String client, String userAgent) {
        String email = normalize(req.email());
        if (users.existsByEmailIgnoreCase(email)) {
            throw ApiException.conflict("Email đã được đăng ký");
        }
        AppUser user = new AppUser(UUID.randomUUID(), email, encoder.encode(req.password()),
            req.displayName().strip(), roleFor(email), clock.instant());
        user.touchLogin(clock.instant()); // đăng ký xong là đã đăng nhập
        // Flush ngay: login_event (ghi bằng JDBC) có khoá ngoại tới app_user.
        users.saveAndFlush(user);
        loginHistory.record(user.getId(), client, userAgent);
        return issue(user, UUID.randomUUID());
    }

    @Transactional
    public AuthResult login(LoginRequest req, String client, String userAgent) {
        AppUser user = users.findByEmailIgnoreCase(normalize(req.email())).orElse(null);
        if (user == null) {
            encoder.matches(req.password(), dummyHash);
            throw invalidCredentials();
        }
        if (!encoder.matches(req.password(), user.getPasswordHash())) {
            throw invalidCredentials();
        }
        // Chỉ báo bị khoá sau khi mật khẩu đúng, để không lộ trạng thái tài khoản cho người đoán mật khẩu.
        if (user.isLocked()) throw lockedAccount();
        user.touchLogin(clock.instant());
        // Chỉ đăng nhập bằng mật khẩu mới ghi lịch sử; gia hạn phiên bằng refresh token thì không.
        loginHistory.record(user.getId(), client, userAgent);
        return issue(user, UUID.randomUUID());
    }

    /**
     * noRollbackFor: khi phát hiện dùng lại token, việc thu hồi cả họ token PHẢI được commit
     * dù sau đó ném 401 (mặc định RuntimeException sẽ rollback và mất tác dụng).
     */
    @Transactional(noRollbackFor = ApiException.class)
    public AuthResult refresh(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw ApiException.unauthorized("Thiếu refresh token");
        }
        RefreshToken token = refreshTokens.findByTokenHash(sha256(rawToken))
            .orElseThrow(() -> ApiException.unauthorized("Refresh token không hợp lệ"));
        Instant now = clock.instant();

        if (token.getRevokedAt() != null) {
            refreshTokens.revokeFamily(token.getFamilyId(), now);
            throw ApiException.unauthorized("Phiên đã bị thu hồi, vui lòng đăng nhập lại");
        }
        if (token.getExpiresAt().isBefore(now)) {
            throw ApiException.unauthorized("Phiên đã hết hạn");
        }
        AppUser user = users.findById(token.getUserId())
            .orElseThrow(() -> ApiException.unauthorized("Tài khoản không tồn tại"));
        if (user.isLocked()) {
            refreshTokens.revokeFamily(token.getFamilyId(), now);
            throw ApiException.unauthorized("Tài khoản đã bị khoá. Vui lòng liên hệ quản trị viên.");
        }

        token.setRevokedAt(now);
        user.touchLogin(now);
        return issue(user, token.getFamilyId());
    }

    @Transactional
    public void logout(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        refreshTokens.findByTokenHash(sha256(rawToken))
            .ifPresent(t -> refreshTokens.revokeFamily(t.getFamilyId(), clock.instant()));
    }

    @Transactional(readOnly = true)
    public UserDto me(UUID userId) {
        return users.findById(userId).map(AuthService::toDto)
            .orElseThrow(() -> ApiException.unauthorized("Tài khoản không tồn tại"));
    }

    // ------------------------------------------------------------- internals

    private AuthResult issue(AppUser user, UUID familyId) {
        Instant now = clock.instant();
        long ttl = props.jwt().accessTtl().toSeconds();

        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer(props.jwt().issuer())
            .issuedAt(now)
            .expiresAt(now.plusSeconds(ttl))
            .subject(user.getId().toString())
            .claim("roles", List.of(user.getRole()))
            .claim("email", user.getEmail())
            .build();
        String access = jwtEncoder.encode(
            JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();

        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        refreshTokens.save(new RefreshToken(UUID.randomUUID(), user.getId(), familyId, sha256(refresh),
            now.plus(props.jwt().refreshTtl()), now));

        return new AuthResult(access, ttl, refresh, toDto(user));
    }

    private String roleFor(String email) {
        String admin = props.auth().bootstrapAdminEmail();
        // Email cấu hình ADMIN_EMAIL nhận Super Admin, nhưng chỉ khi hệ thống chưa có Super Admin nào: luôn đúng một
        // Super Admin (đổi ADMIN_EMAIL sau này không tạo thêm Super Admin). Mọi người tự đăng ký khác là Developer.
        boolean isAdminEmail = admin != null && !admin.isBlank() && admin.strip().equalsIgnoreCase(email);
        return isAdminEmail && users.countByRole(RolePermissions.SUPER_ADMIN) == 0 ? RolePermissions.SUPER_ADMIN : RolePermissions.DEVELOPER;
    }

    private static ApiException lockedAccount() {
        return ApiException.forbidden("Tài khoản đã bị khoá. Vui lòng liên hệ quản trị viên.");
    }

    private static ApiException invalidCredentials() {
        return ApiException.unauthorized("Email hoặc mật khẩu không đúng");
    }

    private static String normalize(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private static UserDto toDto(AppUser u) {
        return new UserDto(u.getId().toString(), u.getEmail(), u.getDisplayName(), u.getRole());
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
