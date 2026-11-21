package com.interviewvault.content;

import java.util.List;

/** Câu trắc nghiệm đã phân tích. `kind`: single (chọn 1) | multiple (chọn nhiều). `answers`: chỉ số 0–3 của phương án đúng. */
public record ParsedQuiz(
    String id,
    String topic,
    String subtopic,
    String level,
    int levelRank,
    String kind,
    List<String> tags,
    String questionMd,
    String codeLanguage,
    String codeText,
    List<String> options,
    List<Integer> answers,
    String explanationMd,
    String articleId) {
}
