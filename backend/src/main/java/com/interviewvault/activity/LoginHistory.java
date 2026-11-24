package com.interviewvault.activity;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Lịch sử đăng nhập (bảng login_event, docs/USER_ACTIVITY_PLAN.md mục 4.1): ghi mỗi lần đăng nhập/đăng ký thành công,
 * không lưu IP, giữ {@link #RETENTION}. Bản ghi cũ bị xoá khi khởi động và khi người đó đăng nhập lại.
 */
@Component
public class LoginHistory {

    public static final Duration RETENTION = Duration.ofDays(90);
    private static final int MAX_UA = 300;
    private static final Logger log = LoggerFactory.getLogger(LoginHistory.class);

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public LoginHistory(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Gọi trong cùng giao dịch với đăng nhập. {@code client}: header X-Client-Type ("mobile" hoặc web mặc định). */
    public void record(UUID userId, String client, String userAgent) {
        Instant now = clock.instant();
        jdbc.update("delete from login_event where user_id = ? and at < ?", userId, Timestamp.from(now.minus(RETENTION)));
        jdbc.update("insert into login_event (user_id, at, client, user_agent) values (?, ?, ?, ?)",
            userId, Timestamp.from(now), clientOf(client), clip(userAgent));
    }

    @EventListener(ApplicationReadyEvent.class)
    public void purgeOld() {
        int n = jdbc.update("delete from login_event where at < ?", Timestamp.from(clock.instant().minus(RETENTION)));
        if (n > 0) log.info("Xoá {} bản ghi đăng nhập cũ hơn {} ngày", n, RETENTION.toDays());
    }

    static String clientOf(String header) {
        return header != null && "mobile".equalsIgnoreCase(header.strip()) ? "mobile" : "web";
    }

    private static String clip(String ua) {
        if (ua == null || ua.isBlank()) return null;
        String s = ua.strip();
        return s.length() <= MAX_UA ? s : s.substring(0, MAX_UA);
    }

    /** "Chrome · macOS" từ User-Agent (đủ để người quản trị nhận ra thiết bị; không cần chính xác tuyệt đối). */
    public static String summarize(String ua) {
        if (ua == null || ua.isBlank()) return "Không rõ thiết bị";
        String u = ua.toLowerCase(Locale.ROOT);
        String browser = u.contains("edg/") ? "Edge" : u.contains("opr/") || u.contains("opera") ? "Opera"
            : u.contains("firefox/") ? "Firefox" : u.contains("chrome/") || u.contains("crios/") ? "Chrome"
            : u.contains("safari/") ? "Safari" : u.contains("okhttp") || u.contains("expo") ? "Ứng dụng" : "Trình duyệt khác";
        String os = u.contains("iphone") || u.contains("ipad") ? "iOS" : u.contains("android") ? "Android"
            : u.contains("mac os x") || u.contains("macintosh") ? "macOS" : u.contains("windows") ? "Windows"
            : u.contains("linux") ? "Linux" : "Hệ điều hành khác";
        return browser + " · " + os;
    }
}
