package com.interviewvault.tutor;

import com.interviewvault.common.ApiException;
import com.interviewvault.domain.Topic;
import com.interviewvault.admin.SettingsService;
import com.interviewvault.repo.QuestionRepository;
import com.interviewvault.repo.UserRepository;
import com.interviewvault.service.ProgressService;
import com.interviewvault.web.dto.TutorDtos.AnswerView;
import com.interviewvault.web.dto.TutorDtos.QuestionView;
import com.interviewvault.articlechat.ArticleChatUsageRepository;
import com.interviewvault.web.dto.TutorDtos.QuotaView;
import com.interviewvault.web.dto.TutorDtos.ReferenceView;
import com.interviewvault.web.dto.TutorDtos.SessionSummary;
import com.interviewvault.web.dto.TutorDtos.SessionView;
import com.interviewvault.web.dto.TutorDtos.TopicStat;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ôn tập với AI: AI đặt câu hỏi ngẫu nhiên, chấm, gợi ý tối đa 2 lần rồi mới hiện đáp án (luồng ở {@link TutorFlow}).
 * Lời gọi AI chạy NGOÀI giao dịch database để không giữ kết nối trong lúc chờ model.
 * Sinh trước một câu kế tiếp ở nền để chuyển câu không phải chờ.
 */
@Service
public class TutorService {

    private static final Logger log = LoggerFactory.getLogger(TutorService.class);
    private static final ZoneId QUOTA_ZONE = ZoneId.of(ProgressService.DEFAULT_TIMEZONE);
    private static final List<String> OPEN = List.of(TutorQuestion.ASKED, TutorQuestion.HINT1, TutorQuestion.HINT2);
    private static final int MAX_GENERATE_TRIES = 3;

    private final TutorSessionRepository sessions;
    private final TutorQuestionRepository questions;
    private final TutorAnswerRepository answers;
    private final TutorReportRepository reports;
    private final QuestionRepository bank;
    private final UserRepository users;
    private final SettingsService settings;
    private final TutorAi ai;
    private final TutorProperties props;
    private final ArticleChatUsageRepository articleChats;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;
    private final Map<UUID, ReentrantLock> locks = new ConcurrentHashMap<>();
    private final Map<UUID, Future<?>> prefetching = new ConcurrentHashMap<>();
    /** Lỗi lần soạn câu gần nhất của từng buổi (hiện cho người dùng, xoá khi soạn lại). */
    private final Map<UUID, String> nextErrors = new ConcurrentHashMap<>();
    private final ExecutorService prefetchPool = new ThreadPoolExecutor(2, 2, 60, TimeUnit.SECONDS,
        new LinkedBlockingQueue<>(50), r -> { Thread t = new Thread(r, "tutor-prefetch"); t.setDaemon(true); return t; },
        new ThreadPoolExecutor.DiscardPolicy());

    public TutorService(TutorSessionRepository sessions, TutorQuestionRepository questions, TutorAnswerRepository answers,
                        TutorReportRepository reports, QuestionRepository bank, UserRepository users,
                        SettingsService settings, TutorAi ai, TutorProperties props,
                        ArticleChatUsageRepository articleChats, Clock clock, PlatformTransactionManager txm) {
        this.articleChats = articleChats;
        this.users = users;
        this.settings = settings;
        this.sessions = sessions;
        this.questions = questions;
        this.answers = answers;
        this.reports = reports;
        this.bank = bank;
        this.ai = ai;
        this.props = props;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
        this.readTx = new TransactionTemplate(txm);
        this.readTx.setReadOnly(true);
    }

    @PreDestroy
    void shutdown() {
        prefetchPool.shutdownNow();
    }

    // ---------------- API ----------------

    public SessionView start(UUID userId) {
        requireEnabled();
        if (!ai.isConfigured()) throw unavailable(true);
        requireQuota(userId);
        TutorSession s = tx.execute(st -> sessions.save(new TutorSession(userId, clock.instant())));
        schedule(s.getId(), userId, true); // soạn câu đầu ở nền; giao diện hỏi lại trạng thái tới khi có câu
        return view(userId, s.getId());
    }

    public SessionView view(UUID userId, UUID sessionId) {
        return readTx.execute(st -> buildView(loadSession(userId, sessionId)));
    }

    public List<SessionSummary> list(UUID userId, int limit) {
        return readTx.execute(st -> sessions.findByUserIdOrderByStartedAtDesc(userId, PageRequest.of(0, Math.min(Math.max(limit, 1), 50)))
            .stream().map(s -> new SessionSummary(s.getId(), s.getStatus(), s.getStartedAt(), s.getEndedAt(), s.getQuestionCount(), s.getPassedCount()))
            .toList());
    }

    public QuotaView quota(UUID userId) {
        return readTx.execute(st -> quotaOf(userId));
    }

    /** Gửi câu trả lời cho câu đang hỏi: AI chấm, rồi đạt → câu mới, chưa đạt → gợi ý / hiện đáp án. */
    public SessionView answer(UUID userId, UUID sessionId, String text, String inputMode) {
        withLock(sessionId, () -> {
            TutorQuestion q = openQuestion(userId, sessionId);
            requireQuota(userId);
            int attemptNo = readTx.execute(st -> answers.countByQuestionId(q.getId())).intValue() + 1;
            AiResult<GradeResult> g = callAi(() -> ai.grade(new GradeRequest(topicName(q.getTopic()), q.getLevel(),
                q.getQuestionMd(), q.getReference(), text.trim(), attemptNo)));
            boolean finished = applyResult(userId, sessionId, q.getId(), attemptNo, text.trim(),
                inputMode == null ? "TEXT" : inputMode, g.value(), g.call());
            if (finished) advance(sessionId, userId);
        });
        return view(userId, sessionId);
    }

    /** "Tôi không biết": coi như chưa đạt, không gọi AI → gợi ý tiếp hoặc hiện đáp án. */
    public SessionView dontKnow(UUID userId, UUID sessionId) {
        withLock(sessionId, () -> {
            TutorQuestion q = openQuestion(userId, sessionId);
            int attemptNo = readTx.execute(st -> answers.countByQuestionId(q.getId())).intValue() + 1;
            boolean finished = applyResult(userId, sessionId, q.getId(), attemptNo, "", "DONT_KNOW", GradeResult.dontKnow(), null);
            if (finished) advance(sessionId, userId);
        });
        return view(userId, sessionId);
    }

    public SessionView skip(UUID userId, UUID sessionId) {
        withLock(sessionId, () -> {
            TutorQuestion q = openQuestion(userId, sessionId);
            tx.executeWithoutResult(st -> {
                TutorQuestion cur = questions.findById(q.getId()).orElseThrow();
                TutorSession s = sessions.findById(sessionId).orElseThrow();
                cur.finish(TutorQuestion.SKIPPED, clock.instant());
                s.recordFinished(false);
            });
            advance(sessionId, userId);
        });
        return view(userId, sessionId);
    }

    /** Hỏi câu tiếp theo khi lần soạn câu trước bị lỗi (ví dụ AI bận): dùng câu chờ nếu có, không thì soạn lại ở nền. */
    public SessionView next(UUID userId, UUID sessionId) {
        withLock(sessionId, () -> {
            TutorSession s = readTx.execute(st -> loadSession(userId, sessionId));
            if (!s.isActive()) throw ApiException.conflict("Buổi ôn đã kết thúc");
            requireEnabled();
            advance(sessionId, userId);
        });
        return view(userId, sessionId);
    }

    public SessionView end(UUID userId, UUID sessionId) {
        tx.executeWithoutResult(st -> loadSession(userId, sessionId).end(clock.instant()));
        return view(userId, sessionId);
    }

    public void report(UUID userId, UUID questionId, String reason) {
        tx.executeWithoutResult(st -> {
            TutorQuestion q = questions.findById(questionId)
                .filter(x -> x.getUserId().equals(userId) && x.getSeq() != null)
                .orElseThrow(() -> ApiException.notFound("Không tìm thấy câu hỏi"));
            if (!reports.existsByQuestionIdAndUserId(q.getId(), userId)) {
                reports.save(new TutorReport(q.getId(), userId, reason.trim(), clock.instant()));
                log.info("Người dùng báo câu hỏi AI sai: question={} reason={}", q.getId(), reason.trim());
            }
        });
    }

    // ---------------- Luồng ----------------

    /** Ghi kết quả chấm, cập nhật trạng thái câu. Trả true nếu câu đã kết thúc. */
    private boolean applyResult(UUID userId, UUID sessionId, UUID questionId, int attemptNo, String text, String mode,
                                GradeResult grade, AiCall call) {
        return Boolean.TRUE.equals(tx.execute(st -> {
            TutorQuestion q = questions.findById(questionId).orElseThrow();
            if (!q.isOpen()) throw ApiException.conflict("Câu hỏi này đã kết thúc");
            TutorFlow.Decision d = TutorFlow.decide(q.getHintsUsed(), grade, props.passScore());
            q.recordScore(grade.score());
            answers.save(new TutorAnswer(questionId, userId, attemptNo, text, mode, grade, d.passed(), call, clock.instant()));
            if (d.step() == TutorFlow.Step.HINT) {
                q.nextHint();
                return false;
            }
            q.finish(d.outcome(), clock.instant());
            sessions.findById(sessionId).orElseThrow().recordFinished(d.passed());
            return true;
        }));
    }

    /** Sau khi một câu kết thúc: đưa câu đã soạn sẵn ra hỏi nếu có, không thì soạn ở nền (không chặn request). */
    private void advance(UUID sessionId, UUID userId) {
        boolean hasOpen = Boolean.TRUE.equals(tx.execute(st -> askQueued(sessionId)));
        schedule(sessionId, userId, !hasOpen);
    }

    /** Trong giao dịch: nếu buổi đang mở mà chưa có câu đang hỏi thì đưa câu chờ (nếu có) ra hỏi. Trả true nếu đã có câu đang hỏi. */
    private boolean askQueued(UUID sessionId) {
        TutorSession s = sessions.findById(sessionId).orElseThrow();
        if (!s.isActive()) return true;
        if (questions.findFirstBySessionIdAndStatusInOrderBySeqDesc(sessionId, OPEN).isPresent()) return true;
        Optional<TutorQuestion> queued = questions.findFirstBySessionIdAndStatusOrderByCreatedAtAsc(sessionId, TutorQuestion.QUEUED);
        queued.ifPresent(q -> q.ask((int) questions.countBySessionIdAndSeqIsNotNull(sessionId) + 1, clock.instant()));
        return queued.isPresent();
    }

    /**
     * Soạn câu hỏi ở nền (tối đa một việc mỗi buổi). {@code needNow}: chưa có câu đang hỏi nên câu soạn xong được hỏi ngay;
     * ngược lại câu được giữ làm câu chờ. Lỗi được ghi vào {@code nextErrors} để giao diện hiện và cho thử lại.
     */
    private void schedule(UUID sessionId, UUID userId, boolean needNow) {
        record Check(boolean active, long queued, int remaining) {}
        Check c = readTx.execute(st -> {
            TutorSession s = sessions.findById(sessionId).orElse(null);
            return new Check(s != null && s.isActive(), questions.countBySessionIdAndStatus(sessionId, TutorQuestion.QUEUED),
                quotaOf(userId).remaining());
        });
        if (!c.active() || (!needNow && c.queued() > 0)) return;
        if (c.remaining() < (needNow ? 1 : 2)) { // soạn trước thì chừa ít nhất 1 lượt để chấm
            if (needNow) nextErrors.put(sessionId, "Bạn đã dùng hết lượt AI hôm nay. Hạn mức được làm mới lúc 0 giờ.");
            return;
        }
        synchronized (prefetching) {
            if (prefetching.containsKey(sessionId)) return;
            nextErrors.remove(sessionId);
            prefetching.put(sessionId, prefetchPool.submit(() -> {
                boolean ok = false;
                try {
                    Generated g = generate(sessionId, userId);
                    tx.executeWithoutResult(st -> {
                        questions.save(new TutorQuestion(sessionId, userId, g.pick(), g.result().value(), g.result().call(), clock.instant()));
                        questions.flush();
                        askQueued(sessionId);
                    });
                    ok = true;
                } catch (ApiException e) {
                    nextErrors.put(sessionId, e.getMessage());
                } catch (RuntimeException e) {
                    log.warn("Soạn câu hỏi lỗi (buổi {}): {}", sessionId, e.getMessage());
                    nextErrors.put(sessionId, "AI đang bận, vui lòng thử lại sau ít phút.");
                } finally {
                    prefetching.remove(sessionId);
                }
                if (ok) schedule(sessionId, userId, false); // chuẩn bị trước câu sau nữa
            }));
        }
    }

    private record Generated(QuestionPick pick, AiResult<GeneratedQuestion> result) {}

    /** Bốc chủ đề/cấp độ/góc hỏi rồi nhờ AI sinh câu; sinh lại (tối đa 2 lần) nếu trùng câu đã có. */
    private Generated generate(UUID sessionId, UUID userId) {
        record Ctx(QuestionPick pick, String topicName, List<String> outline, List<String> bankTitles, List<String> recent) {}
        Ctx c = readTx.execute(st -> {
            String last = questions.recentTopicsInSession(sessionId, PageRequest.of(0, 1)).stream().findFirst().orElse(null);
            QuestionPick pick = QuestionPicker.pick(last, java.util.concurrent.ThreadLocalRandom.current());
            List<String> outline = bank.subtopicsByTopic(pick.topic()).stream().limit(40).toList();
            return new Ctx(pick, topicName(pick.topic()), outline, bank.titlesByTopic(pick.topic()),
                questions.recentQuestionTexts(userId, pick.topic(), PageRequest.of(0, 30)));
        });
        QuestionRequest req = new QuestionRequest(c.pick(), c.topicName(), c.outline(), c.bankTitles(), c.recent());
        AiResult<GeneratedQuestion> res = null;
        long started = System.nanoTime();
        for (int i = 1; i <= MAX_GENERATE_TRIES; i++) {
            res = callAi(() -> ai.generateQuestion(req));
            if (!TextSimilarity.isDuplicate(res.value().question(), c.bankTitles(), c.recent())) break;
            log.info("Câu hỏi AI sinh bị trùng (lần {}): {}", i, res.value().question());
            // Không soạn lại nếu đã tốn quá 45 giây: chấp nhận câu hiện có để người dùng không chờ lâu.
            if (TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started) > 45) break;
        }
        return new Generated(c.pick(), res);
    }

    // ---------------- Tiện ích ----------------

    private TutorQuestion openQuestion(UUID userId, UUID sessionId) {
        return readTx.execute(st -> {
            TutorSession s = loadSession(userId, sessionId);
            if (!s.isActive()) throw ApiException.conflict("Buổi ôn đã kết thúc");
            return questions.findFirstBySessionIdAndStatusInOrderBySeqDesc(sessionId, OPEN)
                .orElseThrow(() -> ApiException.conflict("Chưa có câu hỏi đang chờ trả lời"));
        });
    }

    private TutorSession loadSession(UUID userId, UUID sessionId) {
        return sessions.findByIdAndUserId(sessionId, userId).orElseThrow(() -> ApiException.notFound("Không tìm thấy buổi ôn"));
    }

    private void withLock(UUID sessionId, Runnable r) {
        ReentrantLock lock = locks.computeIfAbsent(sessionId, k -> new ReentrantLock());
        if (!lock.tryLock()) throw ApiException.conflict("Đang xử lý yêu cầu trước, vui lòng chờ");
        try { r.run(); } finally { lock.unlock(); }
    }

    private void requireEnabled() {
        if (!settings.ai().enabled()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Tính năng Luyện tự luận với AI đang tạm tắt. Vui lòng quay lại sau.");
        }
    }

    private <T> AiResult<T> callAi(Supplier<AiResult<T>> op) {
        requireEnabled();
        try {
            return op.get();
        } catch (AiException e) {
            log.warn("Gọi AI thất bại ({}): {}", e.kind(), e.getMessage());
            if (e.kind() == AiException.Kind.OUT_OF_QUOTA) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Tài khoản AI (Gemini) đã hết hạn mức sử dụng. Vui lòng thử lại sau hoặc nâng cấp gói của nhà cung cấp.");
            }
            throw unavailable(e.kind() == AiException.Kind.NOT_CONFIGURED);
        }
    }

    private static ApiException unavailable(boolean notConfigured) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, notConfigured
            ? "Tính năng AI chưa được cấu hình khoá API"
            : "AI đang bận, vui lòng thử lại sau ít phút");
    }

    private void requireQuota(UUID userId) {
        QuotaView q = readTx.execute(st -> quotaOf(userId));
        if (q.remaining() <= 0) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                "Bạn đã dùng hết " + q.limit() + " lượt AI hôm nay. Hạn mức được làm mới lúc 0 giờ.");
        }
    }

    /**
     * Lượt AI hôm nay (giờ Việt Nam), tính từ lần quản trị đặt lại hạn mức nếu có. Hạn mức lấy từ cài đặt AI.
     * Gồm cả lượt Hỏi đáp AI theo bài viết (dùng chung hạn mức).
     */
    private QuotaView quotaOf(UUID userId) {
        Instant dayStart = LocalDate.now(clock.withZone(QUOTA_ZONE)).atStartOfDay(QUOTA_ZONE).toInstant();
        Instant reset = users.findById(userId).map(com.interviewvault.domain.AppUser::getAiQuotaResetAt).orElse(null);
        Instant since = reset != null && reset.isAfter(dayStart) ? reset : dayStart;
        int used = (int) (questions.countByUserIdAndCreatedAtGreaterThanEqual(userId, since)
            + answers.countByUserIdAndProviderNotNullAndCreatedAtGreaterThanEqual(userId, since)
            + articleChats.countByUserIdAndCreatedAtGreaterThanEqual(userId, since));
        int limit = settings.ai().dailyLimit();
        return new QuotaView(used, limit, Math.max(0, limit - used));
    }

    private static String topicName(String slug) {
        return Topic.fromSlug(slug).map(Topic::displayName).orElse(slug);
    }

    private SessionView buildView(TutorSession s) {
        List<TutorQuestion> qs = questions.findBySessionIdAndSeqNotNullOrderBySeqAsc(s.getId());
        Map<UUID, List<TutorAnswer>> byQ = answers.findByQuestionIdInOrderByCreatedAtAsc(qs.stream().map(TutorQuestion::getId).toList())
            .stream().collect(Collectors.groupingBy(TutorAnswer::getQuestionId));
        List<QuestionView> views = new ArrayList<>();
        UUID current = null;
        int first = 0, withHint = 0, revealed = 0, skipped = 0;
        Map<String, int[]> stats = new LinkedHashMap<>();
        for (TutorQuestion q : qs) {
            boolean done = TutorQuestion.DONE.equals(q.getStatus());
            if (q.isOpen()) current = q.getId();
            if (done) {
                switch (q.getOutcome()) {
                    case TutorQuestion.PASSED -> first++;
                    case TutorQuestion.PASSED_WITH_HINT -> withHint++;
                    case TutorQuestion.REVEALED -> revealed++;
                    default -> skipped++;
                }
                int[] st = stats.computeIfAbsent(q.getTopic(), k -> new int[2]);
                st[0]++;
                if (TutorQuestion.PASSED.equals(q.getOutcome()) || TutorQuestion.PASSED_WITH_HINT.equals(q.getOutcome())) st[1]++;
            }
            List<AnswerView> av = byQ.getOrDefault(q.getId(), List.of()).stream().map(a -> new AnswerView(a.getAttemptNo(),
                a.getAnswerText(), a.getInputMode(), a.getVerdict(), a.getScore(), a.getCovered(), a.getMissing(),
                a.getMisconceptions(), a.getFeedback(), a.isPassed(), a.getCreatedAt())).toList();
            TutorReference ref = q.getReference();
            views.add(new QuestionView(q.getId(), q.getSeq(), q.getTopic(), topicName(q.getTopic()), q.getLevel(), q.getAngle(),
                q.getQuestionMd(), q.getStatus(), q.getOutcome(),
                List.copyOf(q.getHints().subList(0, Math.min(q.getHintsUsed(), q.getHints().size()))), av,
                done ? new ReferenceView(ref.keyPoints(), ref.bonusPoints(), ref.pitfalls(), ref.modelAnswer()) : null,
                q.getBestScore(), q.isUsedFallback(), q.getAskedAt(), q.getFinishedAt()));
        }
        List<TopicStat> topics = stats.entrySet().stream()
            .map(e -> new TopicStat(e.getKey(), topicName(e.getKey()), e.getValue()[0], e.getValue()[1])).toList();
        boolean waiting = s.isActive() && current == null;
        return new SessionView(s.getId(), s.getStatus(), s.getStartedAt(), s.getEndedAt(), s.getQuestionCount(), s.getPassedCount(),
            first, withHint, revealed, skipped, current, waiting, waiting && prefetching.containsKey(s.getId()),
            waiting ? nextErrors.get(s.getId()) : null, views, topics, quotaOf(s.getUserId()));
    }
}
