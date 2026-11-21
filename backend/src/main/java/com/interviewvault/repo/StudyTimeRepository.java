package com.interviewvault.repo;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Thời gian học thực tế (giây) mỗi ngày theo múi giờ của người dùng. */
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
            userId, java.sql.Date.valueOf(day), seconds, MAX_SECONDS_PER_DAY);
    }

    public int secondsOn(UUID userId, LocalDate day) {
        Integer v = jdbc.query("select seconds from study_time where user_id = ? and day = ?",
            rs -> rs.next() ? rs.getInt(1) : 0, userId, java.sql.Date.valueOf(day));
        return v == null ? 0 : v;
    }
}
