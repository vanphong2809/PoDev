package com.interviewvault.web.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** DTO nội dung. Slug (topic, level) được trả nguyên bản; nhãn hiển thị do client dịch. */
public final class ContentDtos {

    private ContentDtos() {}

    public record TopicInfo(
        String slug, String name, long articleCount, long questionCount, Map<String, Long> questionsByLevel,
        long quizCount) {}

    /** Phần chỉ có khi đã đăng nhập: tiến độ cá nhân trong chủ đề. progressPercent = % bài đã đọc. */
    public record TopicHubUser(long articlesRead, int progressPercent, long mastered, long dueToday) {}

    /** Trang chủ đề. `user`, `frequentQuestions` chỉ có dữ liệu khi đã đăng nhập (khách không xem bộ câu hỏi). */
    public record TopicHub(
        String slug, String name, long articleCount, long totalReadMinutes, long questionCount, long quizCount,
        TopicHubUser user, ArticleSummary nextArticle, List<QuestionSummary> frequentQuestions) {}

    public record TagCount(String tag, long count) {}

    public record ArticleRef(String id, String slug, String title) {}

    /** Trạng thái của người dùng với một bài viết; null khi chưa đăng nhập. */
    public record ArticleState(boolean read, boolean bookmarked) {}

    /** Trạng thái của người dùng với một câu hỏi; null khi chưa đăng nhập. mastery: NEW | LEARNING | MASTERED. */
    public record QuestionState(String mastery, Instant dueAt, boolean bookmarked) {}

    public record ArticleSummary(
        String id, String slug, String title, String summary, String topic, String subtopic, String level,
        int readTimeMin, List<String> tags, LocalDate updatedAt, ArticleState state) {}

    public record ArticleDetail(
        String id, String slug, String title, String summary, String topic, String subtopic, String level,
        int readTimeMin, List<String> tags, LocalDate updatedAt, ArticleState state,
        String bodyMd, List<String> keyTakeaways,
        List<QuestionSummary> relatedQuestions, List<ArticleSummary> relatedArticles) {}

    public record QuestionSummary(
        String id, String title, String topic, String subtopic, String level, boolean frequent,
        List<String> tags, int estimatedSeconds, ArticleRef article, QuestionState state) {}

    /** Vị trí của câu trong chủ đề (1..total, sắp theo cấp độ rồi id) và câu kế tiếp (null nếu là câu cuối). */
    public record QuestionPosition(int position, long total, String nextId) {}

    public record CodeBlock(String language, String text) {}

    public record QuestionDetail(
        String id, String title, String topic, String subtopic, String level, boolean frequent,
        List<String> tags, int estimatedSeconds, ArticleRef article, QuestionState state,
        String shortAnswer, String detail, CodeBlock code, List<String> followups, List<String> pitfalls) {

        /** Bản không có đáp án, cho vai trò thiếu quyền questions.answer. */
        public QuestionDetail withoutAnswer() {
            return new QuestionDetail(id, title, topic, subtopic, level, frequent, tags, estimatedSeconds, article, state,
                null, null, null, List.of(), List.of());
        }
    }

    /**
     * Câu trắc nghiệm. `type`: single | multiple. `answers`: chỉ số (0–3) các phương án đúng; client tự chấm.
     * `question`, `explanation` là Markdown.
     */
    public record QuizQuestionDto(
        String id, String topic, String subtopic, String level, String type, List<String> tags,
        String question, CodeBlock code, List<String> options, List<Integer> answers,
        String explanation, ArticleRef article) {}

    public record SearchResult(List<ArticleSummary> articles, List<QuestionSummary> questions) {}
}
