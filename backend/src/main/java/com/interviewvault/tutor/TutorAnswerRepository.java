package com.interviewvault.tutor;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TutorAnswerRepository extends JpaRepository<TutorAnswer, UUID> {

    List<TutorAnswer> findByQuestionIdInOrderByCreatedAtAsc(Collection<UUID> questionIds);

    long countByQuestionId(UUID questionId);

    /** Số lần chấm có gọi AI trong khoảng thời gian (dùng cho hạn mức). */
    long countByUserIdAndProviderNotNullAndCreatedAtGreaterThanEqual(UUID userId, Instant since);
}
