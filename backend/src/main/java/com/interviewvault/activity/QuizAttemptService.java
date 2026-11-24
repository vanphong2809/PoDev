package com.interviewvault.activity;

import com.interviewvault.common.ApiException;
import com.interviewvault.domain.Level;
import com.interviewvault.domain.Topic;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Lưu kết quả một lần làm trắc nghiệm theo chủ đề (bảng quiz_attempt, docs/USER_ACTIVITY_PLAN.md mục 4.2).
 * Chấm vẫn ở trình duyệt; server chỉ kiểm tra số liệu hợp lệ để hiển thị ở trang Hoạt động của người dùng.
 */
@Service
public class QuizAttemptService {

    public static final int MAX_QUESTIONS = 200;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public QuizAttemptService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public void record(UUID userId, String topic, String level, int total, int correct, Integer durationSeconds) {
        String t = Topic.fromSlug(topic).map(Topic::slug).orElseThrow(() -> ApiException.badRequest("Chủ đề không tồn tại"));
        String l = level == null || level.isBlank() ? null
            : Level.fromSlug(level).map(Level::slug).orElseThrow(() -> ApiException.badRequest("Cấp độ không hợp lệ"));
        validate(total, correct, durationSeconds);
        jdbc.update("insert into quiz_attempt (id, user_id, topic, level, total, correct, duration_seconds, finished_at) "
                + "values (?, ?, ?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), userId, t, l, total, correct, durationSeconds, Timestamp.from(clock.instant()));
    }

    static void validate(int total, int correct, Integer durationSeconds) {
        if (total < 1 || total > MAX_QUESTIONS) throw ApiException.badRequest("Số câu không hợp lệ");
        if (correct < 0 || correct > total) throw ApiException.badRequest("Số câu đúng không hợp lệ");
        if (durationSeconds != null && (durationSeconds < 0 || durationSeconds > 86_400)) {
            throw ApiException.badRequest("Thời gian làm bài không hợp lệ");
        }
    }
}
