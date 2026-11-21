package com.interviewvault.tutor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TutorSessionRepository extends JpaRepository<TutorSession, UUID> {
    Optional<TutorSession> findByIdAndUserId(UUID id, UUID userId);
    List<TutorSession> findByUserIdOrderByStartedAtDesc(UUID userId, Pageable page);
}
