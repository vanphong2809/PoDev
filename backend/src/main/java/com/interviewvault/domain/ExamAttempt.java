package com.interviewvault.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Một lượt làm bài thi: đang làm dở (IN_PROGRESS) hoặc đã nộp (SUBMITTED) kèm kết quả. */
@Entity
@Table(name = "exam_attempt")
public class ExamAttempt {

    public static final String IN_PROGRESS = "IN_PROGRESS";
    public static final String SUBMITTED = "SUBMITTED";

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "exam_id", nullable = false)
    private String examId;

    @Column(nullable = false)
    private String status;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private Map<String, List<Integer>> answers = new HashMap<>();

    @Column(name = "correct_count")
    private Integer correctCount;

    @Column(name = "total_questions", nullable = false)
    private int totalQuestions;

    private Boolean passed;

    @Column(name = "failed_must_know")
    private Boolean failedMustKnow;

    @Column(name = "duration_seconds")
    private Integer durationSeconds;

    protected ExamAttempt() {}

    public ExamAttempt(UUID userId, String examId, int totalQuestions, Instant now) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.examId = examId;
        this.status = IN_PROGRESS;
        this.startedAt = now;
        this.totalQuestions = totalQuestions;
    }

    public void saveAnswers(Map<String, List<Integer>> a) {
        this.answers = new HashMap<>(a);
    }

    public void submit(Map<String, List<Integer>> a, int correct, boolean passed, boolean failedMustKnow, Instant now) {
        this.answers = new HashMap<>(a);
        this.status = SUBMITTED;
        this.submittedAt = now;
        this.correctCount = correct;
        this.passed = passed;
        this.failedMustKnow = failedMustKnow;
        this.durationSeconds = (int) Math.max(0, now.getEpochSecond() - startedAt.getEpochSecond());
    }

    public boolean isSubmitted() { return SUBMITTED.equals(status); }
    public UUID getId() { return id; }
    public UUID getUserId() { return userId; }
    public String getExamId() { return examId; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getSubmittedAt() { return submittedAt; }
    public Map<String, List<Integer>> getAnswers() { return answers; }
    public Integer getCorrectCount() { return correctCount; }
    public int getTotalQuestions() { return totalQuestions; }
    public Boolean getPassed() { return passed; }
    public Boolean getFailedMustKnow() { return failedMustKnow; }
    public Integer getDurationSeconds() { return durationSeconds; }
}
