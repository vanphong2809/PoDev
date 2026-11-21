package com.interviewvault.tutor;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Một lần trả lời của người dùng cho câu hỏi AI, kèm kết quả chấm. */
@Entity
@Table(name = "tutor_answer")
public class TutorAnswer {

    @Id
    private UUID id;

    @Column(name = "question_id", nullable = false)
    private UUID questionId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "attempt_no", nullable = false)
    private int attemptNo;

    @Column(name = "answer_text", nullable = false)
    private String answerText;

    @Column(name = "input_mode", nullable = false)
    private String inputMode;

    @Column(nullable = false)
    private String verdict;

    @Column(nullable = false)
    private int score;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private List<String> covered = new ArrayList<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private List<String> missing = new ArrayList<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private List<String> misconceptions = new ArrayList<>();

    @Column(nullable = false)
    private String feedback;

    @Column(nullable = false)
    private boolean passed;

    private String provider;

    private String model;

    @Column(name = "used_fallback", nullable = false)
    private boolean usedFallback;

    @Column(name = "input_tokens", nullable = false)
    private int inputTokens;

    @Column(name = "output_tokens", nullable = false)
    private int outputTokens;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected TutorAnswer() {}

    public TutorAnswer(UUID questionId, UUID userId, int attemptNo, String answerText, String inputMode,
                       GradeResult grade, boolean passed, AiCall call, Instant now) {
        this.id = UUID.randomUUID();
        this.questionId = questionId;
        this.userId = userId;
        this.attemptNo = attemptNo;
        this.answerText = answerText;
        this.inputMode = inputMode;
        this.verdict = grade.verdict();
        this.score = grade.score();
        this.covered = new ArrayList<>(grade.covered());
        this.missing = new ArrayList<>(grade.missing());
        this.misconceptions = new ArrayList<>(grade.misconceptions());
        this.feedback = grade.feedback();
        this.passed = passed;
        if (call != null) {
            this.provider = call.provider();
            this.model = call.model();
            this.usedFallback = call.usedFallback();
            this.inputTokens = call.inputTokens();
            this.outputTokens = call.outputTokens();
        }
        this.createdAt = now;
    }

    public UUID getId() { return id; }
    public UUID getQuestionId() { return questionId; }
    public int getAttemptNo() { return attemptNo; }
    public String getAnswerText() { return answerText; }
    public String getInputMode() { return inputMode; }
    public String getVerdict() { return verdict; }
    public int getScore() { return score; }
    public List<String> getCovered() { return covered; }
    public List<String> getMissing() { return missing; }
    public List<String> getMisconceptions() { return misconceptions; }
    public String getFeedback() { return feedback; }
    public boolean isPassed() { return passed; }
    public Instant getCreatedAt() { return createdAt; }
}
