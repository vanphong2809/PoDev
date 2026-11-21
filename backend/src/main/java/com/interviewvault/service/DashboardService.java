package com.interviewvault.service;

import com.interviewvault.common.ApiException;
import com.interviewvault.domain.Article;
import com.interviewvault.domain.ArticleProgress;
import com.interviewvault.domain.AppUser;
import com.interviewvault.domain.Topic;
import com.interviewvault.repo.ArticleProgressRepository;
import com.interviewvault.repo.ArticleReadRepository;
import com.interviewvault.repo.ArticleRepository;
import com.interviewvault.repo.StudyTimeRepository;
import com.interviewvault.repo.TopicCount;
import com.interviewvault.repo.UserQuestionProgressRepository;
import com.interviewvault.repo.UserQuestionProgressRepository.RecallRow;
import com.interviewvault.repo.UserRepository;
import com.interviewvault.web.dto.ContentDtos.ArticleState;
import com.interviewvault.web.dto.ContentDtos.QuestionDetail;
import com.interviewvault.web.dto.ContentDtos.QuestionSummary;
import com.interviewvault.web.dto.ReviewDtos.ReviewCard;
import com.interviewvault.web.dto.ReviewDtos.ReviewQueue;
import com.interviewvault.web.dto.UserDtos.ContinueReading;
import com.interviewvault.web.dto.UserDtos.DashboardResponse;
import com.interviewvault.web.dto.UserDtos.ProgressSummary;
import com.interviewvault.web.dto.UserDtos.RecallCell;
import com.interviewvault.web.dto.UserDtos.TopicReadProgress;
import com.interviewvault.web.dto.UserDtos.WeaknessRow;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Dữ liệu cho màn hình Dashboard của người đã đăng nhập. */
@Service
public class DashboardService {

    /** Thứ tự cột của bản đồ điểm yếu. */
    static final List<String> LEVELS = List.of("basic", "intermediate", "advanced", "expert");
    private static final int PREVIEW = 3;
    private static final int QUEUE_LIMIT = 20;
    private static final int NEW_LIMIT = 10;
    /** Lần chấm gần nhất từ "Nhớ" (grade 2) trở lên được tính là nhớ đúng. */
    private static final int RECALL_GRADE = 2;

    private final ProgressService progress;
    private final ReviewService reviews;
    private final UserRepository users;
    private final StudyTimeRepository studyTime;
    private final ArticleProgressRepository articleProgress;
    private final ArticleRepository articles;
    private final ArticleReadRepository reads;
    private final UserQuestionProgressRepository questionProgress;
    private final UserStateService userState;
    private final Clock clock;

    public DashboardService(ProgressService progress, ReviewService reviews, UserRepository users,
                            StudyTimeRepository studyTime, ArticleProgressRepository articleProgress,
                            ArticleRepository articles, ArticleReadRepository reads,
                            UserQuestionProgressRepository questionProgress, UserStateService userState, Clock clock) {
        this.progress = progress;
        this.reviews = reviews;
        this.users = users;
        this.studyTime = studyTime;
        this.articleProgress = articleProgress;
        this.articles = articles;
        this.reads = reads;
        this.questionProgress = questionProgress;
        this.userState = userState;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public DashboardResponse dashboard(UUID userId, String timezone) {
        ZoneId zone = ProgressService.parseZone(timezone);
        LocalDate today = LocalDate.ofInstant(clock.instant(), zone);
        AppUser user = users.findById(userId).orElseThrow(() -> ApiException.unauthorized("Tài khoản không tồn tại"));

        ProgressSummary summary = progress.summary(userId, timezone);
        ReviewQueue queue = reviews.queue(userId, null, QUEUE_LIMIT, NEW_LIMIT);
        List<QuestionSummary> cards = queue.cards().stream().map(ReviewCard::question)
            .map(DashboardService::toSummary).toList();
        int totalSeconds = cards.stream().mapToInt(QuestionSummary::estimatedSeconds).sum();

        LocalDate interview = user.getInterviewDate();
        Long daysLeft = interview != null && !interview.isBefore(today) ? ChronoUnit.DAYS.between(today, interview) : null;

        return new DashboardResponse(
            summary.streakDays(), summary.longestStreakDays(),
            user.getDailyGoalMinutes(), studyTime.secondsOn(userId, today),
            interview, daysLeft,
            queue.dueCount(), queue.newCount(), cards.size(), (int) Math.ceil(totalSeconds / 60.0),
            cards.subList(0, Math.min(PREVIEW, cards.size())),
            continueReading(userId), topicProgress(userId), weakness(userId));
    }

    @Transactional
    public void addStudyTime(UUID userId, int seconds, String timezone) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), ProgressService.parseZone(timezone));
        studyTime.add(userId, today, seconds);
    }

    @Transactional
    public void saveArticleProgress(UUID userId, String slug, int percent) {
        Article a = articles.findBySlug(slug).orElseThrow(() -> ApiException.notFound("Không tìm thấy bài viết"));
        var now = clock.instant();
        ArticleProgress p = articleProgress.findByUserIdAndArticleId(userId, a.getId())
            .orElseGet(() -> new ArticleProgress(userId, a.getId(), 0, now));
        p.advance(percent, now);
        articleProgress.save(p);
    }

    @Transactional
    public void updateGoals(UUID userId, int dailyGoalMinutes, LocalDate interviewDate) {
        users.findById(userId).orElseThrow(() -> ApiException.unauthorized("Tài khoản không tồn tại"))
            .updateGoals(dailyGoalMinutes, interviewDate);
    }

    // ------------------------------------------------------------- pieces

    private ContinueReading continueReading(UUID userId) {
        List<ArticleProgress> list = articleProgress.findInProgress(userId, PageRequest.of(0, 1));
        if (list.isEmpty()) {
            return null;
        }
        ArticleProgress p = list.get(0);
        Article a = articles.findById(p.getArticleId()).orElse(null);
        if (a == null) {
            return null;
        }
        ArticleState state = userState.articleStates(userId, List.of(a.getId())).get(a.getId());
        return new ContinueReading(ContentMapper.articleSummary(a, state), p.getPercent());
    }

    private List<TopicReadProgress> topicProgress(UUID userId) {
        Map<String, Long> total = articles.countByTopic().stream()
            .collect(Collectors.toMap(TopicCount::getTopic, TopicCount::getTotal));
        Map<String, Long> read = reads.countByTopic(userId).stream()
            .collect(Collectors.toMap(TopicCount::getTopic, TopicCount::getTotal));
        List<TopicReadProgress> out = new ArrayList<>();
        for (Topic t : Topic.values()) {
            long all = total.getOrDefault(t.slug(), 0L);
            if (all > 0) { // chủ đề chưa có bài viết thì không hiện vòng 0%
                out.add(new TopicReadProgress(t.slug(), t.displayName(), Math.min(read.getOrDefault(t.slug(), 0L), all), all));
            }
        }
        return out;
    }

    private List<WeaknessRow> weakness(UUID userId) {
        Map<String, Map<String, RecallRow>> byTopic = new HashMap<>();
        for (RecallRow r : questionProgress.recallByTopicAndLevel(userId)) {
            byTopic.computeIfAbsent(r.getTopic(), k -> new HashMap<>()).put(r.getLevel(), r);
        }
        List<WeaknessRow> out = new ArrayList<>();
        for (Topic t : Topic.values()) {
            Map<String, RecallRow> rows = byTopic.get(t.slug());
            if (rows == null) {
                continue; // chỉ hiện chủ đề đã từng ôn
            }
            List<RecallCell> cells = new ArrayList<>();
            for (String level : LEVELS) {
                RecallRow r = rows.get(level);
                cells.add(r == null || r.getReviewed() == 0 ? new RecallCell(level, null, 0)
                    : new RecallCell(level, (int) Math.round(100.0 * r.getRecalled() / r.getReviewed()), r.getReviewed()));
            }
            out.add(new WeaknessRow(t.slug(), t.displayName(), cells));
        }
        return out;
    }

    private static QuestionSummary toSummary(QuestionDetail d) {
        return new QuestionSummary(d.id(), d.title(), d.topic(), d.subtopic(), d.level(), d.frequent(),
            d.tags(), d.estimatedSeconds(), d.article(), d.state());
    }
}
