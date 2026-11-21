package com.interviewvault.repo;

import com.interviewvault.domain.QuizQuestion;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface QuizQuestionRepository extends JpaRepository<QuizQuestion, String> {

    List<QuizQuestion> findByTopicOrderByLevelRankAscIdAsc(String topic);

    @Query("select q.topic as topic, count(q) as total from QuizQuestion q group by q.topic")
    List<TopicCount> countByTopic();

    @Modifying
    @Query("delete from QuizQuestion q where q.id not in :ids")
    int deleteByIdNotIn(@Param("ids") Collection<String> ids);
}
