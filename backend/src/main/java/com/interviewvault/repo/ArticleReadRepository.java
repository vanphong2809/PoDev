package com.interviewvault.repo;

import com.interviewvault.domain.ArticleRead;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ArticleReadRepository extends JpaRepository<ArticleRead, UUID> {

    Optional<ArticleRead> findByUserIdAndArticleId(UUID userId, String articleId);

    List<ArticleRead> findByUserIdAndArticleIdIn(UUID userId, Collection<String> articleIds);

    long countByUserId(UUID userId);

    /** Số bài đã đọc theo chủ đề. */
    @org.springframework.data.jpa.repository.Query(
        "select a.topic as topic, count(r) as total from ArticleRead r, Article a "
        + "where r.articleId = a.id and r.userId = :userId group by a.topic")
    List<TopicCount> countByTopic(@org.springframework.data.repository.query.Param("userId") UUID userId);
}
