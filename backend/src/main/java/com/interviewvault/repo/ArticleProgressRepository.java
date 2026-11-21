package com.interviewvault.repo;

import com.interviewvault.domain.ArticleProgress;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ArticleProgressRepository extends JpaRepository<ArticleProgress, UUID> {

    Optional<ArticleProgress> findByUserIdAndArticleId(UUID userId, String articleId);

    /** Bài đang đọc dở (1–99%) và chưa đánh dấu đã đọc, mới cập nhật nhất trước. */
    @Query("select p from ArticleProgress p where p.userId = :userId and p.percent between 1 and 99 "
        + "and p.articleId not in (select r.articleId from ArticleRead r where r.userId = :userId) "
        + "order by p.updatedAt desc")
    List<ArticleProgress> findInProgress(@Param("userId") UUID userId, Pageable page);

    /** Như findInProgress nhưng chỉ trong một chủ đề. */
    @Query("select p from ArticleProgress p, Article a where p.articleId = a.id and a.topic = :topic "
        + "and p.userId = :userId and p.percent between 1 and 99 "
        + "and a.id not in (select r.articleId from ArticleRead r where r.userId = :userId) "
        + "order by p.updatedAt desc")
    List<ArticleProgress> findInProgressByTopic(@Param("userId") UUID userId, @Param("topic") String topic, Pageable page);
}
