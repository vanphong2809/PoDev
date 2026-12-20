package com.interviewvault.repo;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Thời gian học thực tế (giây) mỗi ngày theo múi giờ của người dùng và các ngày có hoạt động học. */
@Repository
public class StudyTimeRepository {

    private static final int MAX_SECONDS_PER_DAY = 86_400;

    private final JdbcTemplate jdbc;

    public StudyTimeRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void add(UUID userId, LocalDate day, int seconds) {
        jdbc.update("insert into study_time (user_id, day, seconds) values (?, ?, ?) "
            + "on conflict (user_id, day) do update set seconds = least(study_time.seconds + excluded.seconds, ?)",
            userId, Date.valueOf(day), seconds, MAX_SECONDS_PER_DAY);
    }

    public int secondsOn(UUID userId, LocalDate day) {
        Integer v = jdbc.query("select seconds from study_time where user_id = ? and day = ?",
            rs -> rs.next() ? rs.getInt(1) : 0, userId, Date.valueOf(day));
        return v == null ? 0 : v;
    }

    /** Các ngày lịch (đã lưu theo múi giờ người dùng) có thời gian học thực tế > 0. */
    public List<LocalDate> activeStudyDates(UUID userId, LocalDate since) {
        return jdbc.query("select day from study_time where user_id = ? and day >= ? and seconds > 0",
            (rs, i) -> rs.getDate(1).toLocalDate(), userId, Date.valueOf(since));
    }

    /**
     * Thời điểm các hoạt động học khác ngoài review_log (đọc bài, tiến độ đọc, trắc nghiệm, đề thi,
     * luyện tự luận AI, hỏi AI theo bài) để gom theo múi giờ người dùng ở Java khi tính chuỗi ngày học.
     */
    public List<Instant> otherActivityTimes(UUID userId, Instant since) {
        Timestamp ts = Timestamp.from(since);
        return jdbc.query("""
                select first_read_at as at from article_read where user_id = ? and first_read_at >= ?
                union all
                select last_read_at as at from article_read where user_id = ? and last_read_at >= ?
                union all
                select updated_at as at from article_progress where user_id = ? and percent > 0 and updated_at >= ?
                union all
                select finished_at as at from quiz_attempt where user_id = ? and finished_at >= ?
                union all
                select started_at as at from exam_attempt where user_id = ? and started_at >= ?
                union all
                select submitted_at as at from exam_attempt where user_id = ? and submitted_at is not null and submitted_at >= ?
                union all
                select created_at as at from tutor_answer where user_id = ? and created_at >= ?
                union all
                select created_at as at from article_chat_usage where user_id = ? and created_at >= ?""",
            (rs, i) -> rs.getTimestamp(1).toInstant(),
            userId, ts,
            userId, ts,
            userId, ts,
            userId, ts,
            userId, ts,
            userId, ts,
            userId, ts,
            userId, ts);
    }
}
