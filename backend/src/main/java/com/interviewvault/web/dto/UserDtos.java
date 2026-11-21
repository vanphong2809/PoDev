package com.interviewvault.web.dto;

import com.interviewvault.web.dto.ContentDtos.ArticleSummary;
import com.interviewvault.web.dto.ContentDtos.QuestionSummary;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class UserDtos {

    private UserDtos() {}

    public record TopicProgress(String topic, String name, long totalQuestions, long learning, long mastered, long due) {}

    public record DayActivity(LocalDate date, long reviews) {}

    public record ProgressSummary(
        long totalQuestions, long learning, long mastered, long due, long newCount,
        int streakDays, int longestStreakDays, long reviewsToday,
        long articlesRead, long articlesTotal,
        List<DayActivity> last14Days, List<TopicProgress> byTopic) {}

    // ---------------------------------------------------------------- dashboard

    public record ContinueReading(ArticleSummary article, int percent) {}

    /** Tiến độ đọc bài theo chủ đề: articlesRead / articlesTotal. */
    public record TopicReadProgress(String topic, String name, long articlesRead, long articlesTotal) {}

    /** recallPercent null = chưa ôn câu nào ở cấp độ này. */
    public record RecallCell(String level, Integer recallPercent, long reviewed) {}

    public record WeaknessRow(String topic, String name, List<RecallCell> levels) {}

    public record DashboardResponse(
        int streakDays, int longestStreakDays,
        int dailyGoalMinutes, long todaySeconds,
        LocalDate interviewDate, Long interviewDaysLeft,
        long dueCount, long newCount, int queueSize, int queueMinutes, List<QuestionSummary> queue,
        ContinueReading continueReading,
        List<TopicReadProgress> topics, List<WeaknessRow> weakness) {}

    public record StudyTimeRequest(@NotNull @Min(1) @Max(120) Integer seconds) {}

    public record ArticleProgressRequest(@NotNull @Min(0) @Max(100) Integer percent) {}

    public record GoalsRequest(@NotNull @Min(5) @Max(480) Integer dailyGoalMinutes, LocalDate interviewDate) {}

    /** type: article | question. */
    public record BookmarkItem(String type, String id, String title, String topic, String level, String slug, Instant createdAt) {}
}
