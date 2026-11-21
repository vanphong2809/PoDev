package com.interviewvault.web.dto;

import com.interviewvault.srs.Grade;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class MockDtos {

    private MockDtos() {}

    /** topic/level null = tất cả. */
    public record CreateMockRequest(
        String topic,
        String level,
        Boolean frequentOnly,
        @Min(1) @Max(30) Integer count) {}

    public record AnswerRequest(
        @NotBlank String questionId,
        @NotNull Grade grade,
        @Min(0) @Max(7200) Integer durationSeconds) {}

    /** grade null = chưa trả lời. */
    public record MockItem(int seq, ContentDtos.QuestionDetail question, Grade grade, Integer durationSeconds) {}

    public record MockSessionView(
        UUID id, String status, String topic, String level, boolean frequentOnly,
        int totalQuestions, int answered, Instant startedAt, Instant finishedAt, List<MockItem> items) {}

    public record MockSessionSummary(
        UUID id, String status, String topic, String level, int totalQuestions, int answered,
        Integer scorePercent, Instant startedAt, Instant finishedAt) {}

    public record TopicScore(String topic, String name, int answered, int scorePercent) {}

    public record WeakQuestion(String id, String title, String topic, Grade grade) {}

    public record MockResult(
        UUID id, int totalQuestions, int answered, int scorePercent, double averageSeconds,
        List<TopicScore> byTopic, List<WeakQuestion> weakQuestions, Instant finishedAt) {}
}
