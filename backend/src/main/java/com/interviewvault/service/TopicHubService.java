package com.interviewvault.service;

import com.interviewvault.common.ApiException;
import com.interviewvault.domain.Article;
import com.interviewvault.domain.ArticleProgress;
import com.interviewvault.domain.Question;
import com.interviewvault.domain.Topic;
import com.interviewvault.repo.ArticleProgressRepository;
import com.interviewvault.repo.ArticleReadRepository;
import com.interviewvault.repo.ArticleRepository;
import com.interviewvault.repo.QuestionRepository;
import com.interviewvault.repo.QuizQuestionRepository;
import com.interviewvault.repo.ReviewQueueRepository;
import com.interviewvault.repo.TopicCount;
import com.interviewvault.repo.UserQuestionProgressRepository;
import com.interviewvault.repo.UserQuestionProgressRepository.TopicProgressRow;
import com.interviewvault.srs.Mastery;
import com.interviewvault.web.dto.ContentDtos.ArticleState;
import com.interviewvault.web.dto.ContentDtos.ArticleSummary;
import com.interviewvault.web.dto.ContentDtos.QuestionSummary;
import com.interviewvault.web.dto.ContentDtos.TopicHub;
import com.interviewvault.web.dto.ContentDtos.TopicHubUser;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Dữ liệu trang chủ đề (Web/TopicHub). Khách chỉ nhận phần nội dung công khai; tiến độ và câu hỏi cần đăng nhập. */
@Service
@Transactional(readOnly = true)
public class TopicHubService {

    private static final int FREQUENT_SHOWN = 3;
    private static final int FREQUENT_CANDIDATES = 30;

    private final ArticleRepository articles;
    private final ArticleReadRepository reads;
    private final ArticleProgressRepository articleProgress;
    private final QuestionRepository questions;
    private final QuizQuestionRepository quizzes;
    private final UserQuestionProgressRepository questionProgress;
    private final ReviewQueueRepository queueRepo;
    private final ContentQueryService content;
    private final UserStateService userState;
    private final Clock clock;

    public TopicHubService(ArticleRepository articles, ArticleReadRepository reads,
                           ArticleProgressRepository articleProgress, QuestionRepository questions,
                           QuizQuestionRepository quizzes, UserQuestionProgressRepository questionProgress,
                           ReviewQueueRepository queueRepo, ContentQueryService content,
                           UserStateService userState, Clock clock) {
        this.articles = articles;
        this.reads = reads;
        this.articleProgress = articleProgress;
        this.questions = questions;
        this.quizzes = quizzes;
        this.questionProgress = questionProgress;
        this.queueRepo = queueRepo;
        this.content = content;
        this.userState = userState;
        this.clock = clock;
    }

    public TopicHub hub(String slug, UUID userId) {
        Topic topic = Topic.fromSlug(slug).orElseThrow(() -> ApiException.notFound("Không tìm thấy chủ đề"));
        String t = topic.slug();

        long articleCount = articles.countByTopic().stream()
            .filter(c -> c.getTopic().equals(t)).mapToLong(TopicCount::getTotal).sum();
        long quizCount = quizzes.countByTopic().stream()
            .filter(c -> c.getTopic().equals(t)).mapToLong(TopicCount::getTotal).sum();

        TopicHubUser user = null;
        List<QuestionSummary> frequent = List.of();
        if (userId != null) {
            long read = Math.min(articleCount, reads.countByTopic(userId).stream()
                .filter(c -> c.getTopic().equals(t)).mapToLong(TopicCount::getTotal).sum());
            TopicProgressRow row = questionProgress
                .topicProgress(userId, clock.instant(), Mastery.MASTERED_INTERVAL_DAYS).stream()
                .filter(r -> r.getTopic().equals(t)).findFirst().orElse(null);
            long due = queueRepo.countDue(userId, clock.instant(), t);
            int pct = articleCount == 0 ? 0 : (int) Math.round(100.0 * read / articleCount);
            user = new TopicHubUser(read, pct, row == null ? 0 : row.getMastered(), due);
            frequent = frequentQuestions(t, userId);
        }

        return new TopicHub(t, topic.displayName(), articleCount, articles.sumReadMinutes(t),
            questions.countByTopic(t), quizCount, user, nextArticle(t, userId), frequent);
    }

    /** Bài đang đọc dở trong chủ đề trước, rồi bài chưa đọc cấp thấp nhất; khách: bài cấp thấp nhất. Null nếu đã đọc hết. */
    private ArticleSummary nextArticle(String topic, UUID userId) {
        Article a = null;
        if (userId != null) {
            List<ArticleProgress> inProgress = articleProgress.findInProgressByTopic(userId, topic, PageRequest.of(0, 1));
            if (!inProgress.isEmpty()) {
                a = articles.findById(inProgress.get(0).getArticleId()).orElse(null);
            }
            if (a == null) {
                a = articles.findUnread(topic, userId, PageRequest.of(0, 1)).stream().findFirst().orElse(null);
            }
        } else {
            a = articles.findByTopicOrderByLevelRankAscIdAsc(topic, PageRequest.of(0, 1)).stream().findFirst().orElse(null);
        }
        if (a == null) {
            return null;
        }
        ArticleState state = userState.articleStates(userId, List.of(a.getId())).get(a.getId());
        return ContentMapper.articleSummary(a, state);
    }

    /** Câu "hay gặp" chưa thành thạo trước; chủ đề chưa gắn nhãn hay gặp thì lấy câu đầu theo cấp độ. */
    private List<QuestionSummary> frequentQuestions(String topic, UUID userId) {
        PageRequest page = PageRequest.of(0, FREQUENT_CANDIDATES);
        List<Question> candidates = questions.findByTopicAndFrequentTrueOrderByLevelRankAscIdAsc(topic, page);
        if (candidates.isEmpty()) {
            candidates = questions.findByTopicOrderByLevelRankAscIdAsc(topic, page);
        }
        List<QuestionSummary> all = new ArrayList<>(content.toQuestionSummaries(candidates, userId, null));
        all.sort(Comparator.comparingInt((QuestionSummary q) ->
            q.state() != null && Mastery.MASTERED.name().equals(q.state().mastery()) ? 1 : 0));
        return all.subList(0, Math.min(FREQUENT_SHOWN, all.size()));
    }
}
