package com.interviewvault.articlechat;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ArticleChatUsageRepository extends JpaRepository<ArticleChatUsage, UUID> {

    /** Số lượt hỏi AI theo bài viết trong khoảng thời gian (cộng vào hạn mức lượt AI mỗi ngày). */
    long countByUserIdAndCreatedAtGreaterThanEqual(UUID userId, Instant since);
}
