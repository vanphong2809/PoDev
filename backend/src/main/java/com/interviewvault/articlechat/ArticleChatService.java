package com.interviewvault.articlechat;

import com.interviewvault.common.ApiException;
import com.interviewvault.domain.Article;
import com.interviewvault.repo.ArticleRepository;
import com.interviewvault.tutor.AiException;
import com.interviewvault.tutor.TutorService;
import com.interviewvault.web.dto.ArticleChatDtos.AskRequest;
import com.interviewvault.web.dto.ArticleChatDtos.AskResponse;
import com.interviewvault.web.dto.ArticleChatDtos.ChatOptions;
import com.interviewvault.web.dto.ArticleChatDtos.HistoryItem;
import com.interviewvault.web.dto.ArticleChatDtos.ModelOption;
import com.interviewvault.web.dto.ArticleChatDtos.Source;
import com.interviewvault.web.dto.TutorDtos.QuotaView;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Hỏi đáp AI theo bài viết đang đọc: đưa toàn văn bài vào chỉ dẫn hệ thống, người dùng chọn model Gemini.
 * Mỗi câu trả lời thành công tính 1 lượt AI (dùng chung hạn mức mỗi ngày với Luyện tự luận với AI).
 * Model đã chọn lỗi/quá tải thì chuyển sang model dự phòng (đã chọn chính model dự phòng thì thử lại); tra cứu web lỗi (thường do tài khoản chưa bật thanh toán)
 * thì trả lời không tra cứu.
 */
@Service
public class ArticleChatService {

    private static final Logger log = LoggerFactory.getLogger(ArticleChatService.class);
    private static final Set<AiException.Kind> SEARCH_FAILURE = Set.of(AiException.Kind.OUT_OF_QUOTA, AiException.Kind.REJECTED);
    private static final int MAX_HISTORY_CHARS = 60_000;

    private final ArticleRepository articles;
    private final ArticleChatUsageRepository usages;
    private final TutorService tutor;
    private final ArticleChatAi ai;
    private final ArticleChatProperties props;
    private final Clock clock;
    private final TransactionTemplate tx;

    public ArticleChatService(ArticleRepository articles, ArticleChatUsageRepository usages, TutorService tutor,
                              ArticleChatAi ai, ArticleChatProperties props, Clock clock, PlatformTransactionManager txm) {
        this.articles = articles;
        this.usages = usages;
        this.tutor = tutor;
        this.ai = ai;
        this.props = props;
        this.clock = clock;
        this.tx = new TransactionTemplate(txm);
    }

    public ChatOptions options(UUID userId) {
        List<ModelOption> models = props.modelsOrEmpty().stream().map(m -> new ModelOption(m.id(), m.label(), m.note())).toList();
        return new ChatOptions(models, props.defaultModelOrFirst(), props.webSearch(), tutor.quota(userId));
    }

    public AskResponse ask(UUID userId, String slug, AskRequest req) {
        Article article = articles.findBySlug(slug).orElseThrow(() -> ApiException.notFound("Không tìm thấy bài viết"));
        String model = req.model() == null || req.model().isBlank() ? props.defaultModelOrFirst() : req.model().trim();
        if (model == null || !props.allows(model)) throw ApiException.badRequest("Model không hợp lệ: " + req.model());
        QuotaView quota = tutor.quota(userId);
        if (quota.remaining() <= 0) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                "Bạn đã dùng hết " + quota.limit() + " lượt AI hôm nay. Hạn mức được làm mới lúc 0 giờ.");
        }
        if (!ai.isConfigured()) throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Tính năng AI chưa được cấu hình khoá API");

        boolean wantSearch = req.webSearch() && props.webSearch();
        List<ChatTurn> turns = turns(req.history(), req.question().trim(), props.maxHistoryOrDefault());
        Answer a = answer(article, model, turns, wantSearch);

        tx.executeWithoutResult(st -> usages.save(new ArticleChatUsage(userId, article.getId(), a.model(), a.usedFallback(),
            a.webSearch(), a.reply().inputTokens(), a.reply().outputTokens(), clock.instant())));
        List<Source> sources = a.reply().sources().stream().map(s -> new Source(s.title(), s.url())).toList();
        return new AskResponse(a.reply().text(), a.model(), model, a.usedFallback(), a.webSearch(), sources, tutor.quota(userId));
    }

    private record Answer(ChatReply reply, String model, boolean usedFallback, boolean webSearch) {}

    /** Model đã chọn (có/không tra cứu web) → model dự phòng hoặc thử lại model đã chọn (không tra cứu, tối đa 2 lần). */
    private Answer answer(Article article, String model, List<ChatTurn> turns, boolean wantSearch) {
        AiException last;
        try {
            return new Answer(ai.reply(model, ArticleChatPrompts.system(article, wantSearch), turns, wantSearch), model, false, wantSearch);
        } catch (AiException e) {
            last = e;
            log.warn("Hỏi đáp bài viết: {} lỗi ({}{}): {}", model, e.kind(), wantSearch ? ", có tra cứu web" : "", e.getMessage());
        }
        if (last.kind() == AiException.Kind.REFUSED) throw refused();
        String system = ArticleChatPrompts.system(article, false);
        if (wantSearch && SEARCH_FAILURE.contains(last.kind())) {
            try {
                return new Answer(ai.reply(model, system, turns, false), model, false, false);
            } catch (AiException e) {
                last = e;
                log.warn("Hỏi đáp bài viết: {} không tra cứu web vẫn lỗi ({}): {}", model, e.kind(), e.getMessage());
            }
        }
        // Model đã chọn bận/lỗi → model dự phòng; nếu đã chọn chính model dự phòng thì thử lại nó. Tối đa 2 lần.
        boolean fallback = props.hasFallbackFor(model);
        boolean tryAgain = last.kind() == AiException.Kind.RETRYABLE || last.kind() == AiException.Kind.BAD_OUTPUT;
        if (last.kind() != AiException.Kind.REFUSED && last.kind() != AiException.Kind.NOT_CONFIGURED && (fallback || tryAgain)) {
            String next = fallback ? props.fallbackModel().trim() : model;
            if (!fallback) sleep(1500);
            for (int attempt = 1; attempt <= 2; attempt++) {
                try {
                    return new Answer(ai.reply(next, system, turns, false), next, fallback, false);
                } catch (AiException e) {
                    last = e;
                    log.warn("Hỏi đáp bài viết: {} lỗi lần thử lại {} ({}): {}", next, attempt, e.kind(), e.getMessage());
                    if (attempt == 2 || (e.kind() != AiException.Kind.RETRYABLE && e.kind() != AiException.Kind.BAD_OUTPUT)) break;
                    sleep(1500);
                }
            }
        }
        throw switch (last.kind()) {
            case REFUSED -> refused();
            case NOT_CONFIGURED -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Tính năng AI chưa được cấu hình khoá API");
            case OUT_OF_QUOTA -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                "Model này chưa dùng được với tài khoản Gemini hiện tại (hết hạn mức hoặc cần bật thanh toán). Hãy chọn model khác.");
            default -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI đang bận, vui lòng thử lại sau ít phút hoặc chọn model khác");
        };
    }

    private static ApiException refused() {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "AI từ chối trả lời câu hỏi này. Hãy hỏi lại theo cách khác.");
    }

    /**
     * Lịch sử gửi lên model: giữ {@code maxHistory} tin gần nhất và tối đa {@value #MAX_HISTORY_CHARS} ký tự,
     * bắt đầu bằng tin của người dùng (yêu cầu của Gemini), rồi thêm câu hỏi mới.
     */
    static List<ChatTurn> turns(List<HistoryItem> history, String question, int maxHistory) {
        List<ChatTurn> kept = new ArrayList<>();
        if (history != null) {
            int chars = 0;
            for (int i = history.size() - 1; i >= 0 && kept.size() < maxHistory; i--) {
                HistoryItem h = history.get(i);
                if (h == null || h.text() == null || h.text().isBlank()) continue;
                chars += h.text().length();
                if (chars > MAX_HISTORY_CHARS) break;
                kept.add(0, new ChatTurn(ChatTurn.MODEL.equals(h.role()) ? ChatTurn.MODEL : ChatTurn.USER, h.text()));
            }
        }
        while (!kept.isEmpty() && !ChatTurn.USER.equals(kept.get(0).role())) kept.remove(0);
        kept.add(new ChatTurn(ChatTurn.USER, question));
        return kept;
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
