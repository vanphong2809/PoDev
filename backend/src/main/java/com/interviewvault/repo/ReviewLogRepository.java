package com.interviewvault.repo;

import com.interviewvault.domain.ReviewLog;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReviewLogRepository extends JpaRepository<ReviewLog, Long> {

    /**
     * Thời điểm các lượt ôn từ {@code since}. Gom theo ngày ở Java (ProgressService) chứ không dùng
     * {@code at time zone} trong SQL: trình duyệt có thể gửi tên múi giờ cũ (macOS gửi "Asia/Saigon")
     * mà Java hiểu nhưng Postgres dùng tzdata hệ thống không có (bản Debian chỉ có "Asia/Ho_Chi_Minh").
     */
    @Query("select r.reviewedAt from ReviewLog r where r.userId = :userId and r.reviewedAt >= :since")
    List<Instant> reviewTimes(@Param("userId") UUID userId, @Param("since") Instant since);
}
