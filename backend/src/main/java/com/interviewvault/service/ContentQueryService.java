package com.interviewvault.service;

import com.interviewvault.common.ApiException;
import com.interviewvault.common.PageResponse;
import com.interviewvault.domain.Article;
import com.interviewvault.domain.Level;
import com.interviewvault.domain.Question;
import com.interviewvault.domain.Topic;
import com.interviewvault.domain.UserQuestionProgress;
import com.interviewvault.srs.Mastery;
import jakarta.persistence.criteria.Predicate;
import com.interviewvault.repo.ArticleRepository;
import com.interviewvault.repo.QuestionRepository;
import com.interviewvault.repo.QuizQuestionRepository;
import com.interviewvault.repo.TopicCount;
import com.interviewvault.repo.TopicLevelCount;
import com.interviewvault.web.dto.ContentDtos.ArticleDetail;
import com.interviewvault.web.dto.ContentDtos.ArticleRef;
import com.interviewvault.web.dto.ContentDtos.ArticleState;
import com.interviewvault.web.dto.ContentDtos.ArticleSummary;
import com.interviewvault.web.dto.ContentDtos.QuestionDetail;
import com.interviewvault.web.dto.ContentDtos.QuestionPosition;
import com.interviewvault.web.dto.ContentDtos.QuestionState;
import com.interviewvault.web.dto.ContentDtos.QuestionSummary;
import com.interviewvault.web.dto.ContentDtos.QuizQuestionDto;
import com.interviewvault.web.dto.ContentDtos.SearchResult;
import com.interviewvault.web.dto.ContentDtos.TagCount;
import com.interviewvault.web.dto.ContentDtos.TopicInfo;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Đọc nội dung: chủ đề, bài viết, câu hỏi, tìm kiếm. Trạng thái cá nhân được gắn theo lô nếu có userId. */
@Service
@Transactional(readOnly = true)
public class ContentQueryService {

    static final int MAX_PAGE_SIZE = 100;

    private final ArticleRepository articles;
    private final QuestionRepository questions;
    private final QuizQuestionRepository quizzes;
    private final UserStateService userState;

    public ContentQueryService(ArticleRepository articles, QuestionRepository questions,
                               QuizQuestionRepository quizzes, UserStateService userState) {
        this.articles = articles;
        this.questions = questions;
        this.quizzes = quizzes;
        this.userState = userState;
    }

    // --------------------------------------------------------------- topics

    public List<TopicInfo> topics() {
        Map<String, Long> articleCounts = articles.countByTopic().stream()
            .collect(Collectors.toMap(TopicCount::getTopic, TopicCount::getTotal));

        Map<String, Map<String, Long>> byTopicLevel = new HashMap<>();
        for (TopicLevelCount c : questions.countByTopicAndLevel()) {
            byTopicLevel.computeIfAbsent(c.getTopic(), k -> new HashMap<>()).put(c.getLevel(), c.getTotal());
        }

        Map<String, Long> quizCounts = quizzes.countByTopic().stream()
            .collect(Collectors.toMap(TopicCount::getTopic, TopicCount::getTotal));

        List<TopicInfo> out = new ArrayList<>();
        for (Topic t : Topic.values()) {
            Map<String, Long> levels = new LinkedHashMap<>();
            long total = 0;
            for (Level l : Level.values()) {
                long n = byTopicLevel.getOrDefault(t.slug(), Map.of()).getOrDefault(l.slug(), 0L);
                levels.put(l.slug(), n);
                total += n;
            }
            out.add(new TopicInfo(t.slug(), t.displayName(), articleCounts.getOrDefault(t.slug(), 0L), total, levels,
                quizCounts.getOrDefault(t.slug(), 0L)));
        }
        return out;
    }

    // ---------------------------------------------------------------- quizzes

    /** Toàn bộ câu trắc nghiệm của một chủ đề (khoảng 50 câu), sắp theo cấp độ rồi id; lọc thêm theo level, type. */
    public List<QuizQuestionDto> quizzes(String topic, String level, String type) {
        String t = requireTopic(topic);
        if (notBlank(level)) {
            Level.fromSlug(level).orElseThrow(() -> ApiException.badRequest("level không hợp lệ: " + level));
        }
        if (notBlank(type) && !type.equals("single") && !type.equals("multiple")) {
            throw ApiException.badRequest("type phải là single hoặc multiple");
        }
        var list = quizzes.findByTopicOrderByLevelRankAscIdAsc(t).stream()
            .filter(z -> !notBlank(level) || z.getLevel().equals(level))
            .filter(z -> !notBlank(type) || z.getKind().equals(type))
            .toList();
        Set<String> articleIds = list.stream().map(z -> z.getArticleId()).filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<String, ArticleRef> refs = articleIds.isEmpty() ? Map.of()
            : articles.findByIdIn(articleIds).stream()
                .collect(Collectors.toMap(Article::getId, ContentMapper::articleRef));
        return list.stream().map(z -> ContentMapper.quiz(z, refOf(refs, z.getArticleId()))).toList();
    }

    // ------------------------------------------------------------- articles

    /** Mốc thời gian đọc cho bộ lọc: short < 10 phút, medium 10–20 phút, long > 20 phút. */
    static final int READ_SHORT_MAX = 9;
    static final int READ_MEDIUM_MAX = 20;

    /** Tag phổ biến để làm chip lọc (công khai). */
    public List<TagCount> popularTags(String topic, int limit) {
        String t = notBlank(topic) ? requireTopic(topic) : "";
        return articles.popularTags(t, Math.max(1, Math.min(limit, 30))).stream()
            .map(r -> new TagCount(r.getTag(), r.getTotal())).toList();
    }

    public PageResponse<ArticleSummary> articles(String topic, String level, String q, String sort,
                                                 int page, int size, UUID userId) {
        return articles(topic, level, q, null, null, sort, page, size, userId);
    }

    public PageResponse<ArticleSummary> articles(String topic, String level, String q, String readTime, String tag,
                                                 String sort, int page, int size, UUID userId) {
        List<Specification<Article>> specs = new ArrayList<>();
        if (notBlank(topic)) {
            specs.add(equal("topic", requireTopic(topic)));
        }
        if (notBlank(level)) {
            specs.add(equal("level", requireLevel(level)));
        }
        if (notBlank(q)) {
            specs.add(articleText(q));
        }
        if (notBlank(readTime)) {
            specs.add(readTimeSpec(readTime));
        }
        if (notBlank(tag)) {
            specs.add(tagSpec(tag.strip()));
        }
        Page<Article> result = articles.findAll(Specification.allOf(specs), pageRequest(page, size, articleSort(sort)));
        Map<String, ArticleState> states = userState.articleStates(userId, ids(result.getContent(), Article::getId));
        return PageResponse.of(result, a -> ContentMapper.articleSummary(a, states.get(a.getId())));
    }

    public ArticleDetail article(String slug, UUID userId) {
        Article a = articles.findBySlug(slug).orElseThrow(() -> ApiException.notFound("Không tìm thấy bài viết"));

        List<Question> related = questions.findByArticleIdOrderByLevelRankAscIdAsc(a.getId());
        List<ArticleSummary> relatedArticles = List.of();
        if (!a.getRelatedArticles().isEmpty()) {
            Map<String, Article> bySlug = articles.findBySlugIn(a.getRelatedArticles()).stream()
                .collect(Collectors.toMap(Article::getSlug, x -> x));
            List<Article> ordered = a.getRelatedArticles().stream().map(bySlug::get)
                .filter(java.util.Objects::nonNull).toList();
            Map<String, ArticleState> st = userState.articleStates(userId, ids(ordered, Article::getId));
            relatedArticles = ordered.stream().map(x -> ContentMapper.articleSummary(x, st.get(x.getId()))).toList();
        }

        ArticleState state = userState.articleStates(userId, List.of(a.getId())).get(a.getId());
        // Khách không xem được bộ câu hỏi phỏng vấn nên không trả "câu hỏi liên quan".
        List<QuestionSummary> relatedQuestions = userId == null ? List.of()
            : toQuestionSummaries(related, userId, Map.of(a.getId(), ContentMapper.articleRef(a)));

        return new ArticleDetail(a.getId(), a.getSlug(), a.getTitle(), a.getSummary(), a.getTopic(), a.getSubtopic(),
            a.getLevel(), a.getReadTimeMin(), a.getTags(), a.getUpdatedOn(), state,
            a.getBodyMd(), a.getKeyTakeaways(), relatedQuestions, relatedArticles);
    }

    // ------------------------------------------------------------ questions

    public PageResponse<QuestionSummary> questions(String topic, String level, Boolean frequent, String q,
                                                   String articleSlug, String sort, int page, int size, UUID userId) {
        return questions(topic, level, frequent, q, articleSlug, null, sort, page, size, userId);
    }

    /** `status`: NEW (chưa ôn) | LEARNING | MASTERED, tính theo tiến độ của userId (bắt buộc có userId). */
    public PageResponse<QuestionSummary> questions(String topic, String level, Boolean frequent, String q,
                                                   String articleSlug, String status, String sort, int page, int size,
                                                   UUID userId) {
        List<Specification<Question>> specs = new ArrayList<>();
        if (notBlank(topic)) {
            specs.add(equal("topic", requireTopic(topic)));
        }
        if (notBlank(level)) {
            specs.add(equal("level", requireLevel(level)));
        }
        if (Boolean.TRUE.equals(frequent)) {
            specs.add(equal("frequent", true));
        }
        if (notBlank(q)) {
            specs.add(questionText(q));
        }
        if (notBlank(status)) {
            if (userId == null) {
                throw ApiException.unauthorized("Cần đăng nhập để lọc theo trạng thái");
            }
            specs.add(statusSpec(status, userId));
        }
        if (notBlank(articleSlug)) {
            Article a = articles.findBySlug(articleSlug).orElse(null);
            if (a == null) {
                return new PageResponse<>(List.of(), 0, clampSize(size), 0, 0);
            }
            specs.add(equal("articleId", a.getId()));
        }
        Page<Question> result = questions.findAll(Specification.allOf(specs), pageRequest(page, size, questionSort(sort)));
        List<QuestionSummary> items = toQuestionSummaries(result.getContent(), userId, null);
        return PageResponse.of(result, items);
    }

    public QuestionDetail question(String id, UUID userId) {
        Question q = questions.findById(id).orElseThrow(() -> ApiException.notFound("Không tìm thấy câu hỏi"));
        return toQuestionDetails(List.of(q), userId).get(0);
    }

    public QuestionPosition questionPosition(String id) {
        Question q = questions.findById(id).orElseThrow(() -> ApiException.notFound("Không tìm thấy câu hỏi"));
        long position = questions.positionInTopic(q.getTopic(), q.getLevelRank(), q.getId());
        List<String> next = questions.idsAfter(q.getTopic(), q.getLevelRank(), q.getId(), PageRequest.of(0, 1));
        return new QuestionPosition((int) position, questions.countByTopic(q.getTopic()), next.isEmpty() ? null : next.get(0));
    }

    /** Chi tiết đầy đủ theo đúng thứ tự đầu vào; dùng cho hàng đợi ôn tập và mock interview. */
    public List<QuestionDetail> toQuestionDetails(List<Question> list, UUID userId) {
        Map<String, ArticleRef> refs = articleRefs(list);
        Map<String, QuestionState> states = userState.questionStates(userId, ids(list, Question::getId));
        return list.stream()
            .map(q -> ContentMapper.questionDetail(q, refOf(refs, q.getArticleId()), states.get(q.getId())))
            .toList();
    }

    List<QuestionSummary> toQuestionSummaries(List<Question> list, UUID userId, Map<String, ArticleRef> knownRefs) {
        Map<String, ArticleRef> refs = knownRefs != null ? knownRefs : articleRefs(list);
        Map<String, QuestionState> states = userState.questionStates(userId, ids(list, Question::getId));
        return list.stream()
            .map(q -> ContentMapper.questionSummary(q, refOf(refs, q.getArticleId()), states.get(q.getId())))
            .toList();
    }

    // --------------------------------------------------------------- search

    public SearchResult search(String q, UUID userId) {
        if (q == null || q.strip().length() < 2) {
            throw ApiException.badRequest("Từ khoá tìm kiếm cần ít nhất 2 ký tự");
        }
        Page<Article> a = articles.findAll(articleText(q), PageRequest.of(0, 5, articleSort("level")));
        List<Question> qs = userId == null ? List.of()
            : questions.findAll(questionText(q), PageRequest.of(0, 8, questionSort("frequent"))).getContent();
        Map<String, ArticleState> states = userState.articleStates(userId, ids(a.getContent(), Article::getId));
        return new SearchResult(
            a.getContent().stream().map(x -> ContentMapper.articleSummary(x, states.get(x.getId()))).toList(),
            toQuestionSummaries(qs, userId, null));
    }

    // -------------------------------------------------------------- helpers

    private Map<String, ArticleRef> articleRefs(List<Question> list) {
        List<String> articleIds = list.stream().map(Question::getArticleId)
            .filter(java.util.Objects::nonNull).distinct().toList();
        if (articleIds.isEmpty()) {
            return Map.of();
        }
        return articles.findByIdIn(articleIds).stream()
            .collect(Collectors.toMap(Article::getId, ContentMapper::articleRef));
    }

    /** Map.of() (bất biến) ném NPE khi get(null), nên kiểm tra null trước. */
    private static ArticleRef refOf(Map<String, ArticleRef> refs, String articleId) {
        return articleId == null ? null : refs.get(articleId);
    }

    private static <T> List<String> ids(Collection<T> items, Function<T, String> id) {
        return items.stream().map(id).toList();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String requireTopic(String slug) {
        return Topic.fromSlug(slug).orElseThrow(() -> ApiException.badRequest("topic không hợp lệ: " + slug)).slug();
    }

    private static String requireLevel(String slug) {
        return Level.fromSlug(slug).orElseThrow(() -> ApiException.badRequest("level không hợp lệ: " + slug)).slug();
    }

    private static int clampSize(int size) {
        return Math.max(1, Math.min(size, MAX_PAGE_SIZE));
    }

    private static PageRequest pageRequest(int page, int size, Sort sort) {
        return PageRequest.of(Math.max(0, page), clampSize(size), sort);
    }

    private static Sort articleSort(String sort) {
        String s = sort == null ? "level" : sort;
        return switch (s) {
            case "newest" -> Sort.by(Sort.Order.desc("updatedOn"), Sort.Order.asc("title"));
            case "title" -> Sort.by(Sort.Order.asc("title"));
            case "readTime" -> Sort.by(Sort.Order.asc("readTimeMin"), Sort.Order.asc("title"));
            default -> Sort.by(Sort.Order.asc("levelRank"), Sort.Order.asc("title"));
        };
    }

    private static Sort questionSort(String sort) {
        String s = sort == null ? "frequent" : sort;
        return switch (s) {
            case "level" -> Sort.by(Sort.Order.asc("levelRank"), Sort.Order.asc("id"));
            case "title" -> Sort.by(Sort.Order.asc("title"));
            case "time" -> Sort.by(Sort.Order.asc("estimatedSeconds"), Sort.Order.asc("id"));
            default -> Sort.by(Sort.Order.desc("frequent"), Sort.Order.asc("levelRank"), Sort.Order.asc("id"));
        };
    }

    private static <T> Specification<T> equal(String field, Object value) {
        return (root, query, cb) -> cb.equal(root.get(field), value);
    }

    /** Lọc theo trạng thái học của người dùng bằng subquery trên user_question_progress. */
    private static Specification<Question> statusSpec(String status, UUID userId) {
        Mastery m;
        try {
            m = Mastery.valueOf(status.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("status phải là NEW, LEARNING hoặc MASTERED");
        }
        return (root, query, cb) -> {
            var sq = query.subquery(Long.class);
            var p = sq.from(UserQuestionProgress.class);
            var where = new ArrayList<Predicate>();
            where.add(cb.equal(p.get("questionId"), root.get("id")));
            where.add(cb.equal(p.get("userId"), userId));
            if (m == Mastery.MASTERED) {
                where.add(cb.greaterThanOrEqualTo(p.<Integer>get("intervalDays"), Mastery.MASTERED_INTERVAL_DAYS));
            } else if (m == Mastery.LEARNING) {
                where.add(cb.lessThan(p.<Integer>get("intervalDays"), Mastery.MASTERED_INTERVAL_DAYS));
            }
            sq.select(cb.literal(1L)).where(where.toArray(new Predicate[0]));
            return m == Mastery.NEW ? cb.not(cb.exists(sq)) : cb.exists(sq);
        };
    }

    private static Specification<Article> readTimeSpec(String range) {
        return switch (range) {
            case "short" -> (root, query, cb) -> cb.lessThanOrEqualTo(root.<Integer>get("readTimeMin"), READ_SHORT_MAX);
            case "medium" -> (root, query, cb) -> cb.between(root.<Integer>get("readTimeMin"), READ_SHORT_MAX + 1, READ_MEDIUM_MAX);
            case "long" -> (root, query, cb) -> cb.greaterThan(root.<Integer>get("readTimeMin"), READ_MEDIUM_MAX);
            default -> throw ApiException.badRequest("readTime phải là short, medium hoặc long");
        };
    }

    /** Bài có tag (so khớp chính xác, không phân biệt hoa thường). Dùng toán tử jsonb `?` qua hàm jsonb_exists. */
    private static Specification<Article> tagSpec(String tag) {
        String lower = tag.toLowerCase(Locale.ROOT);
        return (root, query, cb) -> cb.isTrue(cb.function("jsonb_exists", Boolean.class, root.get("tags"), cb.literal(lower)));
    }

    private static Specification<Article> articleText(String text) {
        String pattern = likePattern(text);
        return (root, query, cb) -> cb.or(
            cb.like(cb.lower(root.<String>get("title")), pattern, '\\'),
            cb.like(cb.lower(root.<String>get("summary")), pattern, '\\'),
            cb.like(cb.lower(root.<String>get("subtopic")), pattern, '\\'));
    }

    private static Specification<Question> questionText(String text) {
        String pattern = likePattern(text);
        return (root, query, cb) -> cb.or(
            cb.like(cb.lower(root.<String>get("title")), pattern, '\\'),
            cb.like(cb.lower(root.<String>get("shortAnswer")), pattern, '\\'),
            cb.like(cb.lower(root.<String>get("subtopic")), pattern, '\\'));
    }

    /** `%từ khoá%` với ký tự đặc biệt của LIKE được escape bằng `\`. */
    static String likePattern(String text) {
        String t = text.strip().toLowerCase(Locale.ROOT)
            .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + t + "%";
    }
}
