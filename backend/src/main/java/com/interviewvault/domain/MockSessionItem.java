package com.interviewvault.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "mock_session_item")
public class MockSessionItem {

    @Id
    private UUID id;

    @Column(name = "session_id", nullable = false)
    private UUID sessionId;

    @Column(nullable = false)
    private int seq;

    @Column(name = "question_id", nullable = false)
    private String questionId;

    private Integer grade;

    @Column(name = "duration_seconds")
    private Integer durationSeconds;

    @Column(name = "answered_at")
    private Instant answeredAt;

    protected MockSessionItem() {}

    public MockSessionItem(UUID sessionId, int seq, String questionId) {
        this.id = UUID.randomUUID();
        this.sessionId = sessionId;
        this.seq = seq;
        this.questionId = questionId;
    }

    public void answer(int grade, Integer durationSeconds, Instant now) {
        this.grade = grade;
        this.durationSeconds = durationSeconds;
        this.answeredAt = now;
    }

    public UUID getSessionId() { return sessionId; }
    public int getSeq() { return seq; }
    public String getQuestionId() { return questionId; }
    public Integer getGrade() { return grade; }
    public Integer getDurationSeconds() { return durationSeconds; }
    public Instant getAnsweredAt() { return answeredAt; }
}
