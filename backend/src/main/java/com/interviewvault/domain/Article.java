package com.interviewvault.domain;

import com.interviewvault.content.ParsedArticle;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "article")
public class Article {

    @Id
    private String id;

    @Column(nullable = false)
    private String slug;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private String summary;

    @Column(nullable = false)
    private String topic;

    @Column(nullable = false)
    private String subtopic;

    @Column(nullable = false)
    private String level;

    @Column(name = "level_rank", nullable = false)
    private int levelRank;

    @Column(name = "read_time_min", nullable = false)
    private int readTimeMin;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private List<String> tags = new ArrayList<>();

    @Column(name = "body_md", nullable = false, columnDefinition = "text")
    private String bodyMd;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "key_takeaways", nullable = false, columnDefinition = "jsonb")
    private List<String> keyTakeaways = new ArrayList<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "related_articles", nullable = false, columnDefinition = "jsonb")
    private List<String> relatedArticles = new ArrayList<>();

    @Column(name = "updated_on", nullable = false)
    private LocalDate updatedOn;

    @Column(name = "content_hash", nullable = false)
    private String contentHash;

    @Column(name = "imported_at", nullable = false)
    private Instant importedAt;

    protected Article() {}

    public Article(String id) {
        this.id = id;
    }

    /** Cập nhật toàn bộ trường từ nội dung đã parse. @return true nếu nội dung thay đổi so với lần import trước. */
    public boolean applyFrom(ParsedArticle p, Instant now) {
        boolean changed = !p.contentHash().equals(this.contentHash);
        this.slug = p.slug();
        this.title = p.title();
        this.summary = p.summary();
        this.topic = p.topic();
        this.subtopic = p.subtopic();
        this.level = p.level();
        this.levelRank = p.levelRank();
        this.readTimeMin = p.readTimeMin();
        this.tags = new ArrayList<>(p.tags());
        this.bodyMd = p.bodyMd();
        this.keyTakeaways = new ArrayList<>(p.keyTakeaways());
        this.relatedArticles = new ArrayList<>(p.relatedArticles());
        this.updatedOn = p.updatedOn();
        this.contentHash = p.contentHash();
        this.importedAt = now;
        return changed;
    }

    public String getId() { return id; }
    public String getSlug() { return slug; }
    public String getTitle() { return title; }
    public String getSummary() { return summary; }
    public String getTopic() { return topic; }
    public String getSubtopic() { return subtopic; }
    public String getLevel() { return level; }
    public int getLevelRank() { return levelRank; }
    public int getReadTimeMin() { return readTimeMin; }
    public List<String> getTags() { return tags; }
    public String getBodyMd() { return bodyMd; }
    public List<String> getKeyTakeaways() { return keyTakeaways; }
    public List<String> getRelatedArticles() { return relatedArticles; }
    public LocalDate getUpdatedOn() { return updatedOn; }
    public String getContentHash() { return contentHash; }
}
