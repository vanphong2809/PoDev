package com.interviewvault.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** DTO cho Ôn tập với AI. Đáp án mẫu chỉ có trong {@link QuestionView#reference} khi câu đã kết thúc. */
public final class TutorDtos {

    private TutorDtos() {}

    public record AnswerRequest(
        @NotBlank(message = "Hãy nhập câu trả lời") @Size(max = 4000, message = "Câu trả lời tối đa 4.000 ký tự") String text,
        @Pattern(regexp = "TEXT|VOICE", message = "inputMode phải là TEXT hoặc VOICE") String inputMode) {}

    public record ReportRequest(@NotBlank @Size(max = 1000) String reason) {}

    public record QuotaView(int used, int limit, int remaining) {}

    public record ReferenceView(List<String> keyPoints, List<String> bonusPoints, List<String> pitfalls, String modelAnswer) {}

    public record AnswerView(int attemptNo, String text, String inputMode, String verdict, int score,
                             List<String> covered, List<String> missing, List<String> misconceptions,
                             String feedback, boolean passed, Instant createdAt) {}

    public record QuestionView(UUID id, int seq, String topic, String topicName, String level, String angle,
                               String question, String status, String outcome, List<String> hintsShown,
                               List<AnswerView> answers, ReferenceView reference, Integer bestScore,
                               boolean usedFallback, Instant askedAt, Instant finishedAt) {}

    public record TopicStat(String topic, String topicName, int asked, int passed) {}

    public record SessionView(UUID id, String status, Instant startedAt, Instant endedAt, int questionCount,
                              int passedCount, int passedFirstTry, int passedWithHint, int revealed, int skipped,
                              UUID currentQuestionId, boolean waitingNextQuestion, boolean preparingNext, String nextError,
                              List<QuestionView> questions,
                              List<TopicStat> topics, QuotaView quota) {}

    public record SessionSummary(UUID id, String status, Instant startedAt, Instant endedAt, int questionCount, int passedCount) {}
}
