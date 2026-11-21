package com.interviewvault.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "article_read")
public class ArticleRead {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "article_id", nullable = false)
    private String articleId;

    @Column(name = "first_read_at", nullable = false)
    private Instant firstReadAt;

    @Column(name = "last_read_at", nullable = false)
    private Instant lastReadAt;

    protected ArticleRead() {}

    public ArticleRead(UUID userId, String articleId, Instant now) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.articleId = articleId;
        this.firstReadAt = now;
        this.lastReadAt = now;
    }

    public void touch(Instant now) {
        this.lastReadAt = now;
    }

    public String getArticleId() { return articleId; }
}
