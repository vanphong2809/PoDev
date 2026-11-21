package com.interviewvault.content;

import java.time.LocalDate;
import java.util.List;

public record ParsedArticle(
    String id,
    String slug,
    String title,
    String summary,
    String topic,
    String subtopic,
    String level,
    int levelRank,
    int readTimeMin,
    List<String> tags,
    LocalDate updatedOn,
    List<String> relatedQuestions,
    List<String> relatedArticles,
    String bodyMd,
    List<String> keyTakeaways,
    String contentHash) {
}
