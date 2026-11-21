package com.interviewvault.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "review_log")
public class ReviewLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "question_id", nullable = false)
    private String questionId;

    @Column(nullable = false)
    private int grade;

    @Column(name = "duration_seconds")
    private Integer durationSeconds;

    @Column(nullable = false)
    private String source;

    @Column(name = "reviewed_at", nullable = false)
    private Instant reviewedAt;

    protected ReviewLog() {}

    public ReviewLog(UUID userId, String questionId, int grade, Integer durationSeconds, String source, Instant reviewedAt) {
        this.userId = userId;
        this.questionId = questionId;
        this.grade = grade;
        this.durationSeconds = durationSeconds;
        this.source = source;
        this.reviewedAt = reviewedAt;
    }
}
