package com.interviewvault.tutor;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Người dùng báo câu hỏi hoặc đáp án mẫu do AI sinh bị sai. */
@Entity
@Table(name = "tutor_report")
public class TutorReport {

    @Id
    private UUID id;

    @Column(name = "question_id", nullable = false)
    private UUID questionId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(nullable = false)
    private String reason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private String status = OPEN;

    @Column(name = "resolved_by")
    private UUID resolvedBy;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolution_note")
    private String resolutionNote;

    public static final String OPEN = "OPEN";
    public static final String RESOLVED = "RESOLVED";
    public static final String DISMISSED = "DISMISSED";

    protected TutorReport() {}

    public TutorReport(UUID questionId, UUID userId, String reason, Instant now) {
        this.id = UUID.randomUUID();
        this.questionId = questionId;
        this.userId = userId;
        this.reason = reason;
        this.createdAt = now;
    }

    /** Quản trị xử lý báo cáo: RESOLVED (đã sửa/ghi nhận) hoặc DISMISSED (báo cáo không đúng). */
    public void resolve(String status, String note, UUID by, Instant now) {
        this.status = status;
        this.resolutionNote = note;
        this.resolvedBy = by;
        this.resolvedAt = now;
    }

    public UUID getId() { return id; }
    public UUID getQuestionId() { return questionId; }
    public UUID getUserId() { return userId; }
    public String getReason() { return reason; }
    public Instant getCreatedAt() { return createdAt; }
    public String getStatus() { return status; }
    public Instant getResolvedAt() { return resolvedAt; }
    public String getResolutionNote() { return resolutionNote; }
}
