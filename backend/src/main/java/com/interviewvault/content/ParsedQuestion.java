package com.interviewvault.content;

import java.util.List;

public record ParsedQuestion(
    String id,
    String topic,
    String subtopic,
    String title,
    String level,
    int levelRank,
    boolean frequent,
    List<String> tags,
    int estimatedSeconds,
    String articleId,
    String shortAnswer,
    String detailMd,
    String codeLanguage,
    String codeText,
    List<String> followups,
    List<String> pitfalls) {
}
