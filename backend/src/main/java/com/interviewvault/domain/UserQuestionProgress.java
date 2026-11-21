package com.interviewvault.domain;

import com.interviewvault.srs.Grade;
import com.interviewvault.srs.SrsScheduler;
import com.interviewvault.srs.SrsState;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "user_question_progress")
public class UserQuestionProgress {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "question_id", nullable = false)
    private String questionId;

    @Column(nullable = false)
    private double ease;

    @Column(name = "interval_days", nullable = false)
    private int intervalDays;

    @Column(nullable = false)
    private int repetitions;

    @Column(nullable = false)
    private int lapses;

    @Column(name = "review_count", nullable = false)
    private int reviewCount;

    @Column(name = "last_grade", nullable = false)
    private int lastGrade;

    @Column(name = "due_at", nullable = false)
    private Instant dueAt;

    @Column(name = "last_reviewed_at", nullable = false)
    private Instant lastReviewedAt;

    protected UserQuestionProgress() {}

    public UserQuestionProgress(UUID userId, String questionId, Instant now) {
        SrsState s = SrsState.initial();
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.questionId = questionId;
        this.ease = s.ease();
        this.intervalDays = s.intervalDays();
        this.repetitions = s.repetitions();
        this.lapses = s.lapses();
        this.reviewCount = s.reviewCount();
        this.lastGrade = 0;
        this.dueAt = now;
        this.lastReviewedAt = now;
    }

    public SrsState toState() {
        return new SrsState(ease, intervalDays, repetitions, lapses, reviewCount);
    }

    public void apply(SrsScheduler.Schedule schedule, Grade grade, Instant now) {
        SrsState s = schedule.state();
        this.ease = s.ease();
        this.intervalDays = s.intervalDays();
        this.repetitions = s.repetitions();
        this.lapses = s.lapses();
        this.reviewCount = s.reviewCount();
        this.lastGrade = grade.value();
        this.dueAt = schedule.dueAt();
        this.lastReviewedAt = now;
    }

    public UUID getId() { return id; }
    public UUID getUserId() { return userId; }
    public String getQuestionId() { return questionId; }
    public int getIntervalDays() { return intervalDays; }
    public Instant getDueAt() { return dueAt; }
    public int getLastGrade() { return lastGrade; }
}
