package com.interviewvault.admin;

import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuditLogRepository extends JpaRepository<AuditLog, UUID> {
    Page<AuditLog> findAllByOrderByCreatedAtDesc(Pageable page);

    @Query("select a from AuditLog a where a.actorRole <> :hiddenRole "
        + "and (a.targetUserId is null or not exists (select 1 from AppUser u where u.id = a.targetUserId and u.role = :hiddenRole)) "
        + "order by a.createdAt desc")
    Page<AuditLog> findExcludingRole(@Param("hiddenRole") String hiddenRole, Pageable page);

    Page<AuditLog> findByActorIdOrderByCreatedAtDesc(UUID actorId, Pageable page);
}
