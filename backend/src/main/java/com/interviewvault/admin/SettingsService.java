package com.interviewvault.admin;

import com.interviewvault.tutor.TutorProperties;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cài đặt AI chỉnh được lúc chạy (Super Admin): bật/tắt Ôn tập với AI và hạn mức lượt AI mặc định mỗi ngày.
 * Chưa đặt trong DB thì dùng giá trị trong cấu hình (application.yml / biến môi trường).
 */
@Service
public class SettingsService {

    public static final String TUTOR_ENABLED = "tutor.enabled";
    public static final String TUTOR_DAILY_LIMIT = "tutor.daily_limit";

    public record AiSettings(boolean enabled, int dailyLimit) {}

    private final AppSettingRepository repo;
    private final TutorProperties tutorProps;
    private final Clock clock;
    private final AtomicReference<AiSettings> cached = new AtomicReference<>();

    public SettingsService(AppSettingRepository repo, TutorProperties tutorProps, Clock clock) {
        this.repo = repo;
        this.tutorProps = tutorProps;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public AiSettings ai() {
        AiSettings s = cached.get();
        if (s != null) return s;
        boolean enabled = repo.findById(TUTOR_ENABLED).map(v -> Boolean.parseBoolean(v.getValue())).orElse(true);
        int limit = repo.findById(TUTOR_DAILY_LIMIT).map(v -> parseInt(v.getValue(), tutorProps.dailyLimit())).orElse(tutorProps.dailyLimit());
        s = new AiSettings(enabled, limit);
        cached.set(s);
        return s;
    }

    @Transactional
    public AiSettings updateAi(boolean enabled, int dailyLimit, UUID actorId) {
        put(TUTOR_ENABLED, Boolean.toString(enabled), actorId);
        put(TUTOR_DAILY_LIMIT, Integer.toString(dailyLimit), actorId);
        cached.set(null);
        return new AiSettings(enabled, dailyLimit);
    }

    private void put(String key, String value, UUID actorId) {
        repo.findById(key).ifPresentOrElse(s -> s.set(value, actorId, clock.instant()),
            () -> repo.save(new AppSetting(key, value, actorId, clock.instant())));
    }

    private static int parseInt(String s, int dflt) {
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return dflt; }
    }
}
