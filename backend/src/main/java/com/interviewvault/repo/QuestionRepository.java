package com.interviewvault.repo;

import com.interviewvault.domain.Question;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface QuestionRepository extends JpaRepository<Question, String>, JpaSpecificationExecutor<Question> {

    List<Question> findByIdIn(Collection<String> ids);

    /** Tiêu đề câu hỏi trong ngân hàng theo chủ đề (Ôn tập với AI dùng để tránh hỏi trùng). */
    @Query("select q.title from Question q where q.topic = :topic order by q.levelRank, q.id")
    List<String> titlesByTopic(@Param("topic") String topic);

    /** Các mục kiến thức (subtopic) của chủ đề, làm dàn ý cho AI đặt câu hỏi. */
    @Query("select distinct q.subtopic from Question q where q.topic = :topic and q.subtopic is not null")
    List<String> subtopicsByTopic(@Param("topic") String topic);

    List<Question> findByArticleIdOrderByLevelRankAscIdAsc(String articleId);

    @Query("select q.topic as topic, q.level as level, count(q) as total from Question q group by q.topic, q.level")
    List<TopicLevelCount> countByTopicAndLevel();

    long countByTopic(String topic);

    /** Vị trí (bắt đầu từ 1) của câu trong chủ đề khi sắp theo cấp độ rồi id. */
    @Query("select count(q) from Question q where q.topic = :topic "
        + "and (q.levelRank < :rank or (q.levelRank = :rank and q.id <= :id))")
    long positionInTopic(@Param("topic") String topic, @Param("rank") int levelRank, @Param("id") String id);

    /** Id các câu đứng sau câu hiện tại trong chủ đề (theo cùng thứ tự), dùng Pageable để lấy câu kế tiếp. */
    @Query("select q.id from Question q where q.topic = :topic "
        + "and (q.levelRank > :rank or (q.levelRank = :rank and q.id > :id)) order by q.levelRank asc, q.id asc")
    List<String> idsAfter(@Param("topic") String topic, @Param("rank") int levelRank, @Param("id") String id, Pageable page);

    List<Question> findByTopicAndFrequentTrueOrderByLevelRankAscIdAsc(String topic, Pageable page);

    List<Question> findByTopicOrderByLevelRankAscIdAsc(String topic, Pageable page);

    @Query("select q.id from Question q")
    List<String> findAllIds();

    /** Id câu hỏi theo bộ lọc (dùng cho mock interview). Tham số null = không lọc, nên tách các biến thể rõ ràng. */
    @Query("select q.id from Question q where (:topic = '' or q.topic = :topic) "
        + "and (:level = '' or q.level = :level) and (:frequentOnly = false or q.frequent = true)")
    List<String> findIdsForMock(@Param("topic") String topic, @Param("level") String level,
                                @Param("frequentOnly") boolean frequentOnly);

    @Modifying
    @Query("delete from Question q where q.id not in :ids")
    int deleteByIdNotIn(@Param("ids") Collection<String> ids);
}
