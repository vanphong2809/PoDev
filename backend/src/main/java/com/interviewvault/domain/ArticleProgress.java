package com.interviewvault.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Mức đã cuộn/đọc của một bài (0–100), dùng cho "Tiếp tục đọc". */
@Entity
@Table(name = "article_progress")
public class ArticleProgress {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "article_id", nullable = false)
    private String articleId;

    @Column(nullable = false)
    private int percent;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected ArticleProgress() {}

    public ArticleProgress(UUID userId, String articleId, int percent, Instant now) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.articleId = articleId;
        this.percent = percent;
        this.updatedAt = now;
    }

    /** Chỉ tăng, không giảm: cuộn ngược lên đầu bài không làm mất tiến độ. */
    public void advance(int newPercent, Instant now) {
        this.percent = Math.max(this.percent, newPercent);
        this.updatedAt = now;
    }

    public String getArticleId() { return articleId; }
    public int getPercent() { return percent; }
}
