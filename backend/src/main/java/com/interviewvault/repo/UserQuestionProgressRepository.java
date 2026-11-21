package com.interviewvault.repo;

import com.interviewvault.domain.UserQuestionProgress;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserQuestionProgressRepository extends JpaRepository<UserQuestionProgress, UUID> {

    Optional<UserQuestionProgress> findByUserIdAndQuestionId(UUID userId, String questionId);

    List<UserQuestionProgress> findByUserIdAndQuestionIdIn(UUID userId, Collection<String> questionIds);

    interface TopicProgressRow {
        String getTopic();

        long getTotal();

        long getMastered();

        long getDue();
    }

    interface RecallRow {
        String getTopic();

        String getLevel();

        long getReviewed();

        long getRecalled();
    }

    /** Theo chủ đề × cấp độ: số câu đã ôn và số câu lần chấm gần nhất là "Nhớ" trở lên (grade ≥ 2). */
    @Query("select q.topic as topic, q.level as level, count(p) as reviewed, "
        + "count(case when p.lastGrade >= 2 then 1 end) as recalled "
        + "from UserQuestionProgress p, Question q "
        + "where p.questionId = q.id and p.userId = :userId group by q.topic, q.level")
    List<RecallRow> recallByTopicAndLevel(@Param("userId") UUID userId);

    @Query("select q.topic as topic, count(p) as total, "
        + "count(case when p.intervalDays >= :mastered then 1 end) as mastered, "
        + "count(case when p.dueAt <= :now then 1 end) as due "
        + "from UserQuestionProgress p, Question q "
        + "where p.questionId = q.id and p.userId = :userId group by q.topic")
    List<TopicProgressRow> topicProgress(@Param("userId") UUID userId, @Param("now") Instant now,
                                         @Param("mastered") int masteredIntervalDays);
}
