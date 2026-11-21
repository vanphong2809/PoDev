package com.interviewvault.repo;

import com.interviewvault.domain.Article;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ArticleRepository extends JpaRepository<Article, String>, JpaSpecificationExecutor<Article> {

    Optional<Article> findBySlug(String slug);

    List<Article> findByIdIn(Collection<String> ids);

    List<Article> findBySlugIn(Collection<String> slugs);

    @Query("select a.topic as topic, count(a) as total from Article a group by a.topic")
    List<TopicCount> countByTopic();

    interface TagCount {
        String getTag();

        long getTotal();
    }

    /** Tag phổ biến (xuất hiện ≥ 2 bài), tùy chọn trong một chủ đề (topic rỗng = tất cả). */
    @Query(value = "select t.tag as tag, count(*) as total from article a, jsonb_array_elements_text(a.tags) as t(tag) "
        + "where (:topic = '' or a.topic = :topic) group by t.tag having count(*) >= 2 "
        + "order by total desc, t.tag asc limit :limit", nativeQuery = true)
    List<TagCount> popularTags(@Param("topic") String topic, @Param("limit") int limit);

    @Query("select coalesce(sum(a.readTimeMin), 0) from Article a where a.topic = :topic")
    long sumReadMinutes(@Param("topic") String topic);

    List<Article> findByTopicOrderByLevelRankAscIdAsc(String topic, Pageable page);

    /** Bài chưa đọc của chủ đề, cấp độ thấp trước. */
    @Query("select a from Article a where a.topic = :topic "
        + "and a.id not in (select r.articleId from ArticleRead r where r.userId = :userId) "
        + "order by a.levelRank asc, a.id asc")
    List<Article> findUnread(@Param("topic") String topic, @Param("userId") UUID userId, Pageable page);

    @Modifying
    @Query("delete from Article a where a.id not in :ids")
    int deleteByIdNotIn(@Param("ids") Collection<String> ids);
}
