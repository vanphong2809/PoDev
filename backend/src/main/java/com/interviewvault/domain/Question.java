package com.interviewvault.domain;

import com.interviewvault.content.ParsedQuestion;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "question")
public class Question {

    @Id
    private String id;

    @Column(nullable = false)
    private String topic;

    @Column(nullable = false)
    private String subtopic;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private String level;

    @Column(name = "level_rank", nullable = false)
    private int levelRank;

    @Column(nullable = false)
    private boolean frequent;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private List<String> tags = new ArrayList<>();

    @Column(name = "estimated_seconds", nullable = false)
    private int estimatedSeconds;

    @Column(name = "article_id")
    private String articleId;

    @Column(name = "short_answer", nullable = false, columnDefinition = "text")
    private String shortAnswer;

    @Column(name = "detail_md", nullable = false, columnDefinition = "text")
    private String detailMd;

    @Column(name = "code_language")
    private String codeLanguage;

    @Column(name = "code_text", columnDefinition = "text")
    private String codeText;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private List<String> followups = new ArrayList<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private List<String> pitfalls = new ArrayList<>();

    @Column(name = "imported_at", nullable = false)
    private Instant importedAt;

    protected Question() {}

    public Question(String id) {
        this.id = id;
    }

    public void applyFrom(ParsedQuestion p, Instant now) {
        this.topic = p.topic();
        this.subtopic = p.subtopic();
        this.title = p.title();
        this.level = p.level();
        this.levelRank = p.levelRank();
        this.frequent = p.frequent();
        this.tags = new ArrayList<>(p.tags());
        this.estimatedSeconds = p.estimatedSeconds();
        this.articleId = p.articleId();
        this.shortAnswer = p.shortAnswer();
        this.detailMd = p.detailMd();
        this.codeLanguage = p.codeLanguage();
        this.codeText = p.codeText();
        this.followups = new ArrayList<>(p.followups());
        this.pitfalls = new ArrayList<>(p.pitfalls());
        this.importedAt = now;
    }

    public String getId() { return id; }
    public String getTopic() { return topic; }
    public String getSubtopic() { return subtopic; }
    public String getTitle() { return title; }
    public String getLevel() { return level; }
    public int getLevelRank() { return levelRank; }
    public boolean isFrequent() { return frequent; }
    public List<String> getTags() { return tags; }
    public int getEstimatedSeconds() { return estimatedSeconds; }
    public String getArticleId() { return articleId; }
    public String getShortAnswer() { return shortAnswer; }
    public String getDetailMd() { return detailMd; }
    public String getCodeLanguage() { return codeLanguage; }
    public String getCodeText() { return codeText; }
    public List<String> getFollowups() { return followups; }
    public List<String> getPitfalls() { return pitfalls; }
}
