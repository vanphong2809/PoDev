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

/**
 * Câu hỏi AI sinh cho một buổi ôn. Vòng đời: QUEUED (sinh trước, chưa hiện) → ASKED → HINT1 → HINT2 → DONE.
 * Kết quả cuối: PASSED (đạt ngay), PASSED_WITH_HINT, REVEALED (phải xem đáp án), SKIPPED.
 */
@Entity
@Table(name = "tutor_question")
public class TutorQuestion {

    public static final String QUEUED = "QUEUED";
    public static final String ASKED = "ASKED";
    public static final String HINT1 = "HINT1";
    public static final String HINT2 = "HINT2";
    public static final String DONE = "DONE";

    public static final String PASSED = "PASSED";
    public static final String PASSED_WITH_HINT = "PASSED_WITH_HINT";
    public static final String REVEALED = "REVEALED";
    public static final String SKIPPED = "SKIPPED";

    @Id
    private UUID id;

    @Column(name = "session_id", nullable = false)
    private UUID sessionId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    private Integer seq;

    @Column(nullable = false)
    private String status;

    private String outcome;

    @Column(nullable = false)
    private String topic;

    @Column(nullable = false)
    private String level;

    @Column(nullable = false)
    private String angle;

    @Column(name = "question_md", nullable = false)
    private String questionMd;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private TutorReference reference;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private List<String> hints = new ArrayList<>();

    @Column(name = "hints_used", nullable = false)
    private int hintsUsed;

    @Column(name = "best_score")
    private Integer bestScore;

    @Column(nullable = false)
    private String provider;

    @Column(nullable = false)
    private String model;

    @Column(name = "used_fallback", nullable = false)
    private boolean usedFallback;

    @Column(name = "input_tokens", nullable = false)
    private int inputTokens;

    @Column(name = "output_tokens", nullable = false)
    private int outputTokens;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "asked_at")
    private Instant askedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    protected TutorQuestion() {}

    public TutorQuestion(UUID sessionId, UUID userId, QuestionPick pick, GeneratedQuestion g, AiCall call, Instant now) {
        this.id = UUID.randomUUID();
        this.sessionId = sessionId;
        this.userId = userId;
        this.status = QUEUED;
        this.topic = pick.topic();
        this.level = pick.level();
        this.angle = pick.angle();
        this.questionMd = g.question();
        this.reference = g.reference();
        this.hints = new ArrayList<>(g.hints());
        this.provider = call.provider();
        this.model = call.model();
        this.usedFallback = call.usedFallback();
        this.inputTokens = call.inputTokens();
        this.outputTokens = call.outputTokens();
        this.createdAt = now;
    }

    /** Đưa câu đang chờ ra hỏi với số thứ tự trong buổi. */
    public void ask(int seq, Instant now) {
        this.seq = seq;
        this.status = ASKED;
        this.askedAt = now;
    }

    public void recordScore(int score) {
        bestScore = bestScore == null ? score : Math.max(bestScore, score);
    }

    /** Chuyển sang gợi ý tiếp theo (ASKED → HINT1 → HINT2). */
    public void nextHint() {
        hintsUsed++;
        status = hintsUsed == 1 ? HINT1 : HINT2;
    }

    public void finish(String outcome, Instant now) {
        this.status = DONE;
        this.outcome = outcome;
        this.finishedAt = now;
    }

    public boolean isOpen() { return ASKED.equals(status) || HINT1.equals(status) || HINT2.equals(status); }
    public UUID getId() { return id; }
    public UUID getSessionId() { return sessionId; }
    public UUID getUserId() { return userId; }
    public Integer getSeq() { return seq; }
    public String getStatus() { return status; }
    public String getOutcome() { return outcome; }
    public String getTopic() { return topic; }
    public String getLevel() { return level; }
    public String getAngle() { return angle; }
    public String getQuestionMd() { return questionMd; }
    public TutorReference getReference() { return reference; }
    public List<String> getHints() { return hints; }
    public int getHintsUsed() { return hintsUsed; }
    public Integer getBestScore() { return bestScore; }
    public String getProvider() { return provider; }
    public String getModel() { return model; }
    public boolean isUsedFallback() { return usedFallback; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getAskedAt() { return askedAt; }
    public Instant getFinishedAt() { return finishedAt; }
}
