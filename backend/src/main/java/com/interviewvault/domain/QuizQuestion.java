package com.interviewvault.domain;

import com.interviewvault.content.ParsedQuiz;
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
@Table(name = "quiz_question")
public class QuizQuestion {

    @Id
    private String id;

    @Column(nullable = false)
    private String topic;

    @Column(nullable = false)
    private String subtopic;

    @Column(nullable = false)
    private String level;

    @Column(name = "level_rank", nullable = false)
    private int levelRank;

    @Column(nullable = false)
    private String kind;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private List<String> tags = new ArrayList<>();

    @Column(name = "question_md", nullable = false, columnDefinition = "text")
    private String questionMd;

    @Column(name = "code_language")
    private String codeLanguage;

    @Column(name = "code_text", columnDefinition = "text")
    private String codeText;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private List<String> options = new ArrayList<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private List<Integer> answers = new ArrayList<>();

    @Column(name = "explanation_md", nullable = false, columnDefinition = "text")
    private String explanationMd;

    @Column(name = "article_id")
    private String articleId;

    @Column(name = "imported_at", nullable = false)
    private Instant importedAt;

    protected QuizQuestion() {}

    public QuizQuestion(String id) {
        this.id = id;
    }

    public void applyFrom(ParsedQuiz p, Instant now) {
        this.topic = p.topic();
        this.subtopic = p.subtopic();
        this.level = p.level();
        this.levelRank = p.levelRank();
        this.kind = p.kind();
        this.tags = new ArrayList<>(p.tags());
        this.questionMd = p.questionMd();
        this.codeLanguage = p.codeLanguage();
        this.codeText = p.codeText();
        this.options = new ArrayList<>(p.options());
        this.answers = new ArrayList<>(p.answers());
        this.explanationMd = p.explanationMd();
        this.articleId = p.articleId();
        this.importedAt = now;
    }

    public String getId() { return id; }
    public String getTopic() { return topic; }
    public String getSubtopic() { return subtopic; }
    public String getLevel() { return level; }
    public int getLevelRank() { return levelRank; }
    public String getKind() { return kind; }
    public List<String> getTags() { return tags; }
    public String getQuestionMd() { return questionMd; }
    public String getCodeLanguage() { return codeLanguage; }
    public String getCodeText() { return codeText; }
    public List<String> getOptions() { return options; }
    public List<Integer> getAnswers() { return answers; }
    public String getExplanationMd() { return explanationMd; }
    public String getArticleId() { return articleId; }
}
