package com.interviewvault.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Câu hỏi của một bài thi. `answers` là chỉ số (0–3) các phương án đúng; không bao giờ gửi cho client trước khi nộp bài. */
@Entity
@Table(name = "exam_question")
public class ExamQuestion {

    @Id
    private String id;

    @Column(name = "exam_id", nullable = false)
    private String examId;

    @Column(nullable = false)
    private int seq;

    @Column(nullable = false)
    private String topic;

    @Column(nullable = false)
    private String level;

    @Column(nullable = false)
    private String kind;

    @Column(name = "must_know", nullable = false)
    private boolean mustKnow;

    @Column(name = "source_quiz")
    private String sourceQuiz;

    @Column(name = "question_md", nullable = false)
    private String questionMd;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private List<String> options;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private List<Integer> answers;

    @Column(name = "explanation_md", nullable = false)
    private String explanationMd;

    protected ExamQuestion() {}

    public ExamQuestion(String id, String examId, int seq, String topic, String level, String kind, boolean mustKnow,
                        String sourceQuiz, String questionMd, List<String> options, List<Integer> answers, String explanationMd) {
        this.id = id;
        this.examId = examId;
        this.seq = seq;
        this.topic = topic;
        this.level = level;
        this.kind = kind;
        this.mustKnow = mustKnow;
        this.sourceQuiz = sourceQuiz;
        this.questionMd = questionMd;
        this.options = options;
        this.answers = answers;
        this.explanationMd = explanationMd;
    }

    public String getId() { return id; }
    public String getExamId() { return examId; }
    public int getSeq() { return seq; }
    public String getTopic() { return topic; }
    public String getLevel() { return level; }
    public String getKind() { return kind; }
    public boolean isMustKnow() { return mustKnow; }
    public String getQuestionMd() { return questionMd; }
    public List<String> getOptions() { return options; }
    public List<Integer> getAnswers() { return answers; }
    public String getExplanationMd() { return explanationMd; }
}
