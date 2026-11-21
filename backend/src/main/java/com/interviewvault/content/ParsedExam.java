package com.interviewvault.content;

import java.util.List;

/** Bài thi đã phân tích từ content/exams/exam-NN.yml. */
public record ParsedExam(String id, String title, String description, List<Q> questions) {

    public record Q(String id, String topic, String level, String kind, boolean mustKnow, String sourceQuiz,
                    String question, List<String> options, List<Integer> answers, String explanation) {}
}
