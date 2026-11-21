package com.interviewvault.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "exam")
public class Exam {

    @Id
    private String id;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private String description;

    @Column(name = "question_count", nullable = false)
    private int questionCount;

    @Column(name = "imported_at", nullable = false)
    private Instant importedAt;

    protected Exam() {}

    public Exam(String id, String title, String description, int questionCount, Instant now) {
        this.id = id;
        this.title = title;
        this.description = description;
        this.questionCount = questionCount;
        this.importedAt = now;
    }

    public String getId() { return id; }
    public String getTitle() { return title; }
    public String getDescription() { return description; }
    public int getQuestionCount() { return questionCount; }
}
