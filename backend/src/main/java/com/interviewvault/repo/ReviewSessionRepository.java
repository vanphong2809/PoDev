package com.interviewvault.repo;

import com.interviewvault.domain.ReviewSession;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReviewSessionRepository extends JpaRepository<ReviewSession, UUID> {

    /** Phiên chưa kết thúc, hoạt động gần đây nhất trước. */
    List<ReviewSession> findByUserIdAndFinishedAtIsNullAndUpdatedAtAfterOrderByUpdatedAtDesc(UUID userId, Instant since);
}
