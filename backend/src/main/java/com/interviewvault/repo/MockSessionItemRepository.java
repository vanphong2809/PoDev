package com.interviewvault.repo;

import com.interviewvault.domain.MockSessionItem;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MockSessionItemRepository extends JpaRepository<MockSessionItem, UUID> {

    List<MockSessionItem> findBySessionIdOrderBySeqAsc(UUID sessionId);

    List<MockSessionItem> findBySessionIdInOrderBySeqAsc(Collection<UUID> sessionIds);

    Optional<MockSessionItem> findBySessionIdAndQuestionId(UUID sessionId, String questionId);
}
