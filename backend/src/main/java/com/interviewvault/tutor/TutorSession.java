package com.interviewvault.tutor;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Một buổi "Ôn tập với AI": hỏi liên tục các câu ngẫu nhiên tới khi người dùng kết thúc. */
@Entity
@Table(name = "tutor_session")
public class TutorSession {

    public static final String ACTIVE = "ACTIVE";
    public static final String ENDED = "ENDED";

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(nullable = false)
    private String status;

    @Column(name = "question_count", nullable = false)
    private int questionCount;

    @Column(name = "passed_count", nullable = false)
    private int passedCount;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    protected TutorSession() {}

    public TutorSession(UUID userId, Instant now) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.status = ACTIVE;
        this.startedAt = now;
    }

    public void recordFinished(boolean passed) {
        questionCount++;
        if (passed) passedCount++;
    }

    public void end(Instant now) {
        if (ACTIVE.equals(status)) {
            status = ENDED;
            endedAt = now;
        }
    }

    public boolean isActive() { return ACTIVE.equals(status); }
    public UUID getId() { return id; }
    public UUID getUserId() { return userId; }
    public String getStatus() { return status; }
    public int getQuestionCount() { return questionCount; }
    public int getPassedCount() { return passedCount; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getEndedAt() { return endedAt; }
}
