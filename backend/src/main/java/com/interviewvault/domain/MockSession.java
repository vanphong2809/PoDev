package com.interviewvault.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "mock_session")
public class MockSession {

    public static final String IN_PROGRESS = "IN_PROGRESS";
    public static final String FINISHED = "FINISHED";

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    private String topic;

    private String level;

    @Column(name = "frequent_only", nullable = false)
    private boolean frequentOnly;

    @Column(name = "total_questions", nullable = false)
    private int totalQuestions;

    @Column(nullable = false)
    private String status;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    protected MockSession() {}

    public MockSession(UUID userId, String topic, String level, boolean frequentOnly, int totalQuestions, Instant now) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.topic = topic;
        this.level = level;
        this.frequentOnly = frequentOnly;
        this.totalQuestions = totalQuestions;
        this.status = IN_PROGRESS;
        this.startedAt = now;
    }

    public void finish(Instant now) {
        this.status = FINISHED;
        this.finishedAt = now;
    }

    public boolean isFinished() { return FINISHED.equals(status); }

    public UUID getId() { return id; }
    public UUID getUserId() { return userId; }
    public String getTopic() { return topic; }
    public String getLevel() { return level; }
    public boolean isFrequentOnly() { return frequentOnly; }
    public int getTotalQuestions() { return totalQuestions; }
    public String getStatus() { return status; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getFinishedAt() { return finishedAt; }
}
