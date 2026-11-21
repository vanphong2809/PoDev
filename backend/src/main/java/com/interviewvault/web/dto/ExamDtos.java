package com.interviewvault.web.dto;

import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ExamDtos {

    private ExamDtos() {}

    /** Một dòng trong danh sách bài thi, kèm thành tích của người dùng. */
    public record ExamSummary(
        String id, String title, String description, int questionCount, int attempts, Integer bestCorrect,
        boolean passedBefore, UUID inProgressAttemptId) {}

    /** Câu hỏi gửi cho client khi đang làm bài: KHÔNG có đáp án đúng và không lộ câu nào là câu nền tảng. */
    public record ExamQuestionView(String id, int seq, String topic, String level, String type, String question, List<String> options) {}

    public record ExamAttemptView(
        UUID attemptId, String examId, String title, Instant startedAt, int total, int passMark, int mustKnowCount,
        List<ExamQuestionView> questions, Map<String, List<Integer>> answers) {}

    public record AnswersRequest(@NotNull Map<String, List<Integer>> answers) {}

    public record ExamReviewItem(
        String id, int seq, String topic, String level, String type, String question, List<String> options,
        List<Integer> selected, List<Integer> correctAnswers, boolean correct, boolean mustKnow, String explanation) {}

    public record ExamResult(
        UUID attemptId, String examId, String title, int correct, int total, int passMark, boolean passed,
        boolean failedMustKnow, int mustKnowTotal, int mustKnowWrong, int durationSeconds, Instant submittedAt,
        List<ExamReviewItem> review) {}

    public record AttemptHistoryItem(
        UUID id, String examId, String title, Instant submittedAt, int correct, int total, boolean passed,
        boolean failedMustKnow, int durationSeconds) {}
}
