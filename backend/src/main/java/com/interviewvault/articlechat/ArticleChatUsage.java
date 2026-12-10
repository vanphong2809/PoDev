package com.interviewvault.articlechat;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * Một lượt hỏi AI theo bài viết đã được trả lời (dùng để tính hạn mức lượt AI và thống kê).
 * Không lưu nội dung câu hỏi/câu trả lời: lịch sử hội thoại chỉ nằm ở trình duyệt.
 */
@Entity
@Table(name = "article_chat_usage")
public class ArticleChatUsage {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "article_id", nullable = false)
    private String articleId;

    @Column(nullable = false)
    private String model;

    @Column(name = "used_fallback", nullable = false)
    private boolean usedFallback;

    @Column(name = "web_search", nullable = false)
    private boolean webSearch;

    @Column(name = "input_tokens", nullable = false)
    private int inputTokens;

    @Column(name = "output_tokens", nullable = false)
    private int outputTokens;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ArticleChatUsage() {}

    public ArticleChatUsage(UUID userId, String articleId, String model, boolean usedFallback, boolean webSearch,
                            int inputTokens, int outputTokens, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.articleId = articleId;
        this.model = model;
        this.usedFallback = usedFallback;
        this.webSearch = webSearch;
        this.inputTokens = inputTokens;
        this.outputTokens = outputTokens;
        this.createdAt = createdAt;
    }

    public UUID getId() { return id; }
    public UUID getUserId() { return userId; }
    public String getArticleId() { return articleId; }
    public String getModel() { return model; }
    public boolean isUsedFallback() { return usedFallback; }
    public boolean isWebSearch() { return webSearch; }
    public int getInputTokens() { return inputTokens; }
    public int getOutputTokens() { return outputTokens; }
    public Instant getCreatedAt() { return createdAt; }
}
