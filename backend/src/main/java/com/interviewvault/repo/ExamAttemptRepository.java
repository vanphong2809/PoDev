package com.interviewvault.repo;

import com.interviewvault.domain.ExamAttempt;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ExamAttemptRepository extends JpaRepository<ExamAttempt, UUID> {

    Optional<ExamAttempt> findFirstByUserIdAndExamIdAndStatusOrderByStartedAtDesc(UUID userId, String examId, String status);

    List<ExamAttempt> findByUserIdAndStatusOrderBySubmittedAtDesc(UUID userId, String status);

    List<ExamAttempt> findByUserIdAndStatus(UUID userId, String status);
}
