package com.interviewvault.tutor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TutorQuestionRepository extends JpaRepository<TutorQuestion, UUID> {

    List<TutorQuestion> findBySessionIdAndSeqNotNullOrderBySeqAsc(UUID sessionId);

    Optional<TutorQuestion> findFirstBySessionIdAndStatusOrderByCreatedAtAsc(UUID sessionId, String status);

    /** Các câu đã hỏi người dùng gần đây (mọi buổi) để tránh hỏi lại. */
    @Query("select q.questionMd from TutorQuestion q where q.userId = :userId and q.topic = :topic order by q.createdAt desc")
    List<String> recentQuestionTexts(@Param("userId") UUID userId, @Param("topic") String topic, Pageable page);

    @Query("select q.topic from TutorQuestion q where q.sessionId = :sessionId order by q.createdAt desc")
    List<String> recentTopicsInSession(@Param("sessionId") UUID sessionId, Pageable page);

    long countByUserIdAndCreatedAtGreaterThanEqual(UUID userId, Instant since);

    long countBySessionIdAndStatus(UUID sessionId, String status);

    long countBySessionIdAndSeqIsNotNull(UUID sessionId);

    Optional<TutorQuestion> findFirstBySessionIdAndStatusInOrderBySeqDesc(UUID sessionId, java.util.Collection<String> statuses);
}
