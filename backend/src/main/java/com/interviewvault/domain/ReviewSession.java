package com.interviewvault.domain;

import com.interviewvault.srs.Grade;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Một lượt ôn tập liên tục: tổng số thẻ, đã chấm bao nhiêu và theo từng mức. */
@Entity
@Table(name = "review_session")
public class ReviewSession {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    private String topic;

    @Column(name = "total_cards", nullable = false)
    private int totalCards;

    @Column(nullable = false)
    private int answered;

    @Column(nullable = false)
    private int forgot;

    @Column(nullable = false)
    private int hard;

    @Column(nullable = false)
    private int good;

    @Column(nullable = false)
    private int easy;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    protected ReviewSession() {}

    public ReviewSession(UUID userId, String topic, int totalCards, Instant now) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.topic = topic;
        this.totalCards = totalCards;
        this.startedAt = now;
        this.updatedAt = now;
    }

    /** Ghi nhận một thẻ đã chấm; đủ số thẻ thì kết thúc phiên. */
    public void record(Grade grade, Instant now) {
        answered++;
        switch (grade) {
            case FORGOT -> forgot++;
            case HARD -> hard++;
            case GOOD -> good++;
            case EASY -> easy++;
        }
        updatedAt = now;
        if (answered >= totalCards) {
            finishedAt = now;
        }
    }

    public void finish(Instant now) {
        finishedAt = now;
        updatedAt = now;
    }

    public UUID getId() { return id; }
    public UUID getUserId() { return userId; }
    public String getTopic() { return topic; }
    public int getTotalCards() { return totalCards; }
    public int getAnswered() { return answered; }
    public int getForgot() { return forgot; }
    public int getHard() { return hard; }
    public int getGood() { return good; }
    public int getEasy() { return easy; }
    public Instant getFinishedAt() { return finishedAt; }
}
