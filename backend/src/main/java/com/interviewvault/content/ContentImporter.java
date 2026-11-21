package com.interviewvault.content;

import com.interviewvault.config.AppProperties;
import com.interviewvault.domain.Article;
import com.interviewvault.domain.Question;
import com.interviewvault.domain.QuizQuestion;
import com.interviewvault.repo.ArticleRepository;
import com.interviewvault.repo.QuestionRepository;
import com.interviewvault.repo.QuizQuestionRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Nhập nội dung từ thư mục `content/` (Markdown + YAML) vào DB. Idempotent theo `id`:
 * chạy lại bao nhiêu lần cũng cho cùng kết quả. Mọi thứ trong một transaction: lỗi định dạng
 * ở bất kỳ file nào thì không thay đổi gì trong DB.
 */
@Service
public class ContentImporter {

    private static final Logger log = LoggerFactory.getLogger(ContentImporter.class);

    public record ImportReport(
        int articlesTotal, int articlesChanged, int articlesPruned,
        int questionsTotal, int questionsPruned, int quizzesTotal, int quizzesPruned, long millis) {}

    private final AppProperties props;
    private final ArticleRepository articles;
    private final QuestionRepository questions;
    private final QuizQuestionRepository quizzes;
    private final Clock clock;

    public ContentImporter(AppProperties props, ArticleRepository articles, QuestionRepository questions,
                           QuizQuestionRepository quizzes, Clock clock) {
        this.props = props;
        this.articles = articles;
        this.questions = questions;
        this.quizzes = quizzes;
        this.clock = clock;
    }

    @Transactional
    public ImportReport importAll() {
        long t0 = System.nanoTime();
        Path root = Path.of(props.content().path()).toAbsolutePath().normalize();
        Path articleDir = root.resolve("articles");
        Path questionDir = root.resolve("questions");
        if (!Files.isDirectory(articleDir) || !Files.isDirectory(questionDir)) {
            throw new ContentException(root.toString(),
                "không thấy thư mục articles/ và questions/ (kiểm tra app.content.path hoặc biến CONTENT_PATH)");
        }

        // Parse hết trước khi chạm DB: lỗi định dạng thì dừng sớm, DB giữ nguyên.
        List<ParsedArticle> parsedArticles = new ArrayList<>();
        for (Path p : listFiles(articleDir, ".md")) {
            parsedArticles.add(ContentParser.parseArticle(p.getFileName().toString(), read(p)));
        }
        List<ParsedQuestion> parsedQuestions = new ArrayList<>();
        for (Path p : listFiles(questionDir, ".yml")) {
            parsedQuestions.addAll(ContentParser.parseQuestions(p.getFileName().toString(), read(p)));
        }
        if (parsedArticles.isEmpty() || parsedQuestions.isEmpty()) {
            throw new ContentException(root.toString(), "không có bài viết hoặc câu hỏi nào để nhập");
        }
        validateCrossLinks(parsedArticles, parsedQuestions);

        // Trắc nghiệm: thư mục quizzes/ là tuỳ chọn (chủ đề chưa có thì bỏ qua).
        List<ParsedQuiz> parsedQuizzes = new ArrayList<>();
        Path quizDir = root.resolve("quizzes");
        if (Files.isDirectory(quizDir)) {
            for (Path p : listFiles(quizDir, ".yml")) {
                parsedQuizzes.addAll(ContentParser.parseQuizzes(p.getFileName().toString(), read(p)));
            }
        }
        validateQuizzes(parsedArticles, parsedQuizzes);

        Instant now = clock.instant();
        int changed = 0;
        for (ParsedArticle p : parsedArticles) {
            Article a = articles.findById(p.id()).orElseGet(() -> new Article(p.id()));
            if (a.applyFrom(p, now)) {
                changed++;
            }
            articles.save(a);
        }
        for (ParsedQuestion p : parsedQuestions) {
            Question q = questions.findById(p.id()).orElseGet(() -> new Question(p.id()));
            q.applyFrom(p, now);
            questions.save(q);
        }

        for (ParsedQuiz p : parsedQuizzes) {
            QuizQuestion z = quizzes.findById(p.id()).orElseGet(() -> new QuizQuestion(p.id()));
            z.applyFrom(p, now);
            quizzes.save(z);
        }

        int prunedArticles = 0;
        int prunedQuestions = 0;
        int prunedQuizzes = 0;
        if (props.content().prune()) {
            prunedArticles = articles.deleteByIdNotIn(parsedArticles.stream().map(ParsedArticle::id).toList());
            prunedQuestions = questions.deleteByIdNotIn(parsedQuestions.stream().map(ParsedQuestion::id).toList());
            if (parsedQuizzes.isEmpty()) {
                prunedQuizzes = (int) quizzes.count();
                quizzes.deleteAll();
            } else {
                prunedQuizzes = quizzes.deleteByIdNotIn(parsedQuizzes.stream().map(ParsedQuiz::id).toList());
            }
        }

        long millis = (System.nanoTime() - t0) / 1_000_000;
        ImportReport report = new ImportReport(parsedArticles.size(), changed, prunedArticles,
            parsedQuestions.size(), prunedQuestions, parsedQuizzes.size(), prunedQuizzes, millis);
        log.info("Content import: {}", report);
        return report;
    }

    /** Kiểm tra liên kết chéo hai chiều giữa bài viết và câu hỏi (giống content/tools/validate_content.py). */
    static void validateCrossLinks(List<ParsedArticle> articleList, List<ParsedQuestion> questionList) {
        Map<String, ParsedArticle> byId = new HashMap<>();
        Set<String> slugs = new HashSet<>();
        for (ParsedArticle a : articleList) {
            if (byId.put(a.id(), a) != null) {
                throw new ContentException("articles", "trùng id bài viết: " + a.id());
            }
            if (!slugs.add(a.slug())) {
                throw new ContentException("articles", "trùng slug: " + a.slug());
            }
        }
        Map<String, ParsedQuestion> qById = new HashMap<>();
        for (ParsedQuestion q : questionList) {
            if (qById.put(q.id(), q) != null) {
                throw new ContentException("questions", "trùng id câu hỏi: " + q.id());
            }
        }
        for (ParsedQuestion q : questionList) {
            if (q.articleId() == null) {
                continue;
            }
            ParsedArticle a = byId.get(q.articleId());
            if (a == null) {
                throw new ContentException(q.id(), "article không tồn tại: " + q.articleId());
            }
            if (!a.relatedQuestions().contains(q.id())) {
                throw new ContentException(q.id(), "bài " + a.id() + " không liệt kê câu hỏi này trong relatedQuestions");
            }
        }
        for (ParsedArticle a : articleList) {
            for (String qid : a.relatedQuestions()) {
                ParsedQuestion q = qById.get(qid);
                if (q == null) {
                    throw new ContentException(a.slug(), "relatedQuestions tham chiếu câu không tồn tại: " + qid);
                }
                if (!a.id().equals(q.articleId())) {
                    throw new ContentException(a.slug(), qid + " không trỏ ngược về bài này (field article)");
                }
            }
            for (String s : a.relatedArticles()) {
                if (!slugs.contains(s)) {
                    throw new ContentException(a.slug(), "relatedArticles tham chiếu slug không tồn tại: " + s);
                }
            }
        }
    }

    /** Id trắc nghiệm duy nhất; `article` (nếu có) phải trỏ tới bài viết tồn tại. */
    static void validateQuizzes(List<ParsedArticle> articleList, List<ParsedQuiz> quizList) {
        Set<String> articleIds = new HashSet<>();
        for (ParsedArticle a : articleList) {
            articleIds.add(a.id());
        }
        Set<String> seen = new HashSet<>();
        for (ParsedQuiz z : quizList) {
            if (!seen.add(z.id())) {
                throw new ContentException("quizzes", "trùng id trắc nghiệm: " + z.id());
            }
            if (z.articleId() != null && !articleIds.contains(z.articleId())) {
                throw new ContentException(z.id(), "article không tồn tại: " + z.articleId());
            }
        }
    }

    private static List<Path> listFiles(Path dir, String suffix) {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().endsWith(suffix)).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Không đọc được thư mục " + dir, e);
        }
    }

    private static String read(Path p) {
        try {
            return Files.readString(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Không đọc được file " + p, e);
        }
    }
}
