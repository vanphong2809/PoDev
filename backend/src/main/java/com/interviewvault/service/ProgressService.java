package com.interviewvault.service;

import com.interviewvault.common.ApiException;
import com.interviewvault.domain.Article;
import com.interviewvault.domain.ArticleRead;
import com.interviewvault.domain.Topic;
import com.interviewvault.repo.ArticleReadRepository;
import com.interviewvault.repo.ArticleRepository;
import com.interviewvault.repo.QuestionRepository;
import com.interviewvault.repo.ReviewLogRepository;
import com.interviewvault.repo.StudyTimeRepository;
import com.interviewvault.repo.TopicLevelCount;
import com.interviewvault.repo.UserQuestionProgressRepository;
import com.interviewvault.repo.UserQuestionProgressRepository.TopicProgressRow;
import com.interviewvault.srs.Mastery;
import com.interviewvault.web.dto.UserDtos.DayActivity;
import com.interviewvault.web.dto.UserDtos.ProgressSummary;
import com.interviewvault.web.dto.UserDtos.TopicProgress;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Tổng hợp tiến độ học và ghi nhận đã đọc bài viết. */
@Service
public class ProgressService {

    public static final String DEFAULT_TIMEZONE = "Asia/Ho_Chi_Minh";
    private static final int HISTORY_DAYS = 400;

    private final UserQuestionProgressRepository progress;
    private final QuestionRepository questions;
    private final ReviewLogRepository logs;
    private final ArticleRepository articles;
    private final ArticleReadRepository reads;
    private final StudyTimeRepository studyTime;
    private final Clock clock;

    public ProgressService(UserQuestionProgressRepository progress, QuestionRepository questions,
                           ReviewLogRepository logs, ArticleRepository articles,
                           ArticleReadRepository reads, StudyTimeRepository studyTime, Clock clock) {
        this.progress = progress;
        this.questions = questions;
        this.logs = logs;
        this.articles = articles;
        this.reads = reads;
        this.studyTime = studyTime;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public ProgressSummary summary(UUID userId, String timezone) {
        ZoneId zone = parseZone(timezone);
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, zone);

        Map<String, Long> totalByTopic = new HashMap<>();
        for (TopicLevelCount c : questions.countByTopicAndLevel()) {
            totalByTopic.merge(c.getTopic(), c.getTotal(), Long::sum);
        }
        Map<String, TopicProgressRow> rows = progress
            .topicProgress(userId, now, Mastery.MASTERED_INTERVAL_DAYS).stream()
            .collect(Collectors.toMap(TopicProgressRow::getTopic, r -> r));

        List<TopicProgress> byTopic = new ArrayList<>();
        long total = 0;
        long learning = 0;
        long mastered = 0;
        long due = 0;
        for (Topic t : Topic.values()) {
            long topicTotal = totalByTopic.getOrDefault(t.slug(), 0L);
            TopicProgressRow r = rows.get(t.slug());
            long m = r == null ? 0 : r.getMastered();
            long started = r == null ? 0 : r.getTotal();
            long d = r == null ? 0 : r.getDue();
            byTopic.add(new TopicProgress(t.slug(), t.displayName(), topicTotal, started - m, m, d));
            total += topicTotal;
            learning += started - m;
            mastered += m;
            due += d;
        }
        long newCount = Math.max(0, total - learning - mastered);

        Instant since = now.minus(HISTORY_DAYS, ChronoUnit.DAYS);
        Map<LocalDate, Long> perDay = countPerDay(logs.reviewTimes(userId, since), zone);
        Set<LocalDate> activeDays = collectActiveDays(
            perDay.keySet(),
            studyTime.activeStudyDates(userId, today.minusDays(HISTORY_DAYS)),
            studyTime.otherActivityTimes(userId, since),
            zone);

        List<DayActivity> last14 = new ArrayList<>();
        for (int i = 13; i >= 0; i--) {
            LocalDate day = today.minusDays(i);
            last14.add(new DayActivity(day, perDay.getOrDefault(day, 0L)));
        }

        return new ProgressSummary(total, learning, mastered, due, newCount,
            StreakCalculator.currentStreak(activeDays, today), StreakCalculator.longestStreak(activeDays),
            perDay.getOrDefault(today, 0L), reads.countByUserId(userId), articles.count(), last14, byTopic);
    }

    @Transactional
    public void markArticleRead(UUID userId, String slug) {
        Article article = articles.findBySlug(slug)
            .orElseThrow(() -> ApiException.notFound("Không tìm thấy bài viết"));
        Instant now = clock.instant();
        ArticleRead read = reads.findByUserIdAndArticleId(userId, article.getId())
            .orElseGet(() -> new ArticleRead(userId, article.getId(), now));
        read.touch(now);
        reads.save(read);
    }

    /** Hợp nhất tất cả các ngày có hoạt động học (ôn thẻ, thời gian học, đọc bài, trắc nghiệm, đề thi, luyện AI). */
    static Set<LocalDate> collectActiveDays(Set<LocalDate> reviewDays, List<LocalDate> studyDays,
                                            List<Instant> activityTimes, ZoneId zone) {
        Set<LocalDate> activeDays = new HashSet<>(reviewDays);
        activeDays.addAll(studyDays);
        for (Instant at : activityTimes) {
            if (at != null) {
                activeDays.add(LocalDate.ofInstant(at, zone));
            }
        }
        return activeDays;
    }

    /** Đếm lượt ôn theo ngày lịch của múi giờ người dùng. */
    static Map<LocalDate, Long> countPerDay(List<Instant> reviewTimes, ZoneId zone) {
        Map<LocalDate, Long> perDay = new HashMap<>();
        for (Instant at : reviewTimes) {
            perDay.merge(LocalDate.ofInstant(at, zone), 1L, Long::sum);
        }
        return perDay;
    }

    static ZoneId parseZone(String timezone) {
        try {
            return ZoneId.of(timezone == null || timezone.isBlank() ? DEFAULT_TIMEZONE : timezone.strip());
        } catch (DateTimeException e) {
            throw ApiException.badRequest("Múi giờ không hợp lệ: " + timezone);
        }
    }
}
