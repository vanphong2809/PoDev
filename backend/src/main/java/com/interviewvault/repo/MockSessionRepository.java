package com.interviewvault.repo;

import com.interviewvault.domain.MockSession;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MockSessionRepository extends JpaRepository<MockSession, UUID> {

    Optional<MockSession> findByIdAndUserId(UUID id, UUID userId);

    List<MockSession> findByUserIdOrderByStartedAtDesc(UUID userId, Pageable pageable);
}
