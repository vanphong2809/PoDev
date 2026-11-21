package com.interviewvault.config;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Vai trò và trạng thái khoá của người dùng, đọc từ database (cache ngắn 30 giây).
 * Quyền của mỗi request lấy từ đây chứ không tin vào claim trong JWT, nên khoá tài khoản hay đổi vai trò
 * có hiệu lực ngay (khu quản trị gọi {@link #evict} sau khi thay đổi).
 */
@Component
public class UserAccessCache {

    public record Access(String role, boolean locked) {}

    private record Entry(Optional<Access> access, Instant loadedAt) {}

    private static final Duration TTL = Duration.ofSeconds(30);

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final Map<UUID, Entry> cache = new ConcurrentHashMap<>();

    public UserAccessCache(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public Optional<Access> get(UUID userId) {
        Instant now = clock.instant();
        Entry e = cache.get(userId);
        if (e != null && e.loadedAt().plus(TTL).isAfter(now)) return e.access();
        Optional<Access> a = jdbc.query("select role, locked from app_user where id = ?",
            rs -> rs.next() ? Optional.of(new Access(rs.getString(1), rs.getBoolean(2))) : Optional.<Access>empty(), userId);
        cache.put(userId, new Entry(a, now));
        return a;
    }

    public void evict(UUID userId) {
        cache.remove(userId);
    }
}
