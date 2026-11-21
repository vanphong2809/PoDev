package com.interviewvault.tutor;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TutorReportRepository extends JpaRepository<TutorReport, UUID> {
    org.springframework.data.domain.Page<TutorReport> findByStatusOrderByCreatedAtDesc(String status, org.springframework.data.domain.Pageable page);
    org.springframework.data.domain.Page<TutorReport> findAllByOrderByCreatedAtDesc(org.springframework.data.domain.Pageable page);
    long countByStatus(String status);
    boolean existsByQuestionIdAndUserId(UUID questionId, UUID userId);
}
