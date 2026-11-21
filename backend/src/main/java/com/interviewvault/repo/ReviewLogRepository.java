package com.interviewvault.repo;

import com.interviewvault.domain.ReviewLog;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReviewLogRepository extends JpaRepository<ReviewLog, Long> {

    interface DayCount {
        java.sql.Date getD();

        long getC();
    }

    /** Số lượt ôn theo ngày (tính theo múi giờ của người dùng). */
    @Query(value = "select cast((reviewed_at at time zone :tz) as date) as d, count(*) as c "
        + "from review_log where user_id = :userId and reviewed_at >= :since "
        + "group by 1 order by 1", nativeQuery = true)
    List<DayCount> dayCounts(@Param("userId") UUID userId, @Param("since") Instant since, @Param("tz") String tz);
}
