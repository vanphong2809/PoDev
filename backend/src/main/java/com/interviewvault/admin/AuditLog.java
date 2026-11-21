package com.interviewvault.admin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Một dòng nhật ký thao tác quản trị. */
@Entity
@Table(name = "admin_audit_log")
public class AuditLog {

    @Id
    private UUID id;
    @Column(name = "actor_id", nullable = false)
    private UUID actorId;
    @Column(name = "actor_email", nullable = false)
    private String actorEmail;
    @Column(name = "actor_role", nullable = false)
    private String actorRole;
    @Column(nullable = false)
    private String action;
    @Column(name = "target_user_id")
    private UUID targetUserId;
    @Column(name = "target_email")
    private String targetEmail;
    private String detail;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected AuditLog() {}

    public AuditLog(UUID actorId, String actorEmail, String actorRole, String action, UUID targetUserId,
                    String targetEmail, String detail, Instant now) {
        this.id = UUID.randomUUID();
        this.actorId = actorId;
        this.actorEmail = actorEmail;
        this.actorRole = actorRole;
        this.action = action;
        this.targetUserId = targetUserId;
        this.targetEmail = targetEmail;
        this.detail = detail == null ? null : (detail.length() > 1000 ? detail.substring(0, 1000) : detail);
        this.createdAt = now;
    }

    public UUID getId() { return id; }
    public UUID getActorId() { return actorId; }
    public String getActorEmail() { return actorEmail; }
    public String getActorRole() { return actorRole; }
    public String getAction() { return action; }
    public UUID getTargetUserId() { return targetUserId; }
    public String getTargetEmail() { return targetEmail; }
    public String getDetail() { return detail; }
    public Instant getCreatedAt() { return createdAt; }
}
