package com.interviewvault.tutor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Phần chung cho các nhà cung cấp gọi qua HTTP: timeout, thử lại 1 lần với lỗi tạm thời hoặc JSON sai,
 * đổi lỗi HTTP thành {@link AiException}. Không bao giờ ghi khoá API ra log.
 */
abstract class HttpTutorAi implements TutorAi {

    private static final Logger log = LoggerFactory.getLogger(HttpTutorAi.class);
    /** Lần gọi đầu + tối đa 2 lần thử lại với lỗi tạm thời (quá tải, timeout); JSON sai chỉ thử lại 1 lần. */
    private static final int MAX_ATTEMPTS = 3;
    private static final long RETRY_BUDGET_SECONDS = 90;

    protected final TutorProperties.Provider cfg;
    protected final ObjectMapper mapper;
    protected final RestClient http;
    /** Số lần gọi tối đa; model chính có dự phòng chỉ gọi 1 lần để chuyển sang dự phòng ngay khi lỗi/quá giờ. */
    private int maxAttempts = MAX_ATTEMPTS;

    protected HttpTutorAi(TutorProperties.Provider cfg, ObjectMapper mapper) {
        this.cfg = cfg;
        this.mapper = mapper;
        Duration timeout = cfg.timeout() == null ? Duration.ofSeconds(60) : cfg.timeout();
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        rf.setReadTimeout(timeout);
        this.http = RestClient.builder().baseUrl(cfg.baseUrl()).requestFactory(rf).build();
    }

    protected abstract String providerName();

    /** Không thử lại: dùng khi đã có model dự phòng phía sau. */
    HttpTutorAi singleAttempt() {
        this.maxAttempts = 1;
        return this;
    }

    int maxAttempts() {
        return maxAttempts;
    }

    @Override
    public boolean isConfigured() {
        return cfg != null && cfg.configured();
    }

    /** Gọi model với system prompt, nội dung và schema; trả JSON văn bản kèm số token. */
    protected abstract RawResult call(String system, String user, Map<String, Object> schema, String schemaName);

    protected record RawResult(String text, int inputTokens, int outputTokens) {}

    @Override
    public AiResult<GeneratedQuestion> generateQuestion(QuestionRequest request) {
        return withRetry(() -> {
            RawResult r = call(TutorPrompts.QUESTION_SYSTEM, TutorPrompts.questionUser(request), TutorPrompts.QUESTION_SCHEMA, "tutor_question");
            return new AiResult<>(TutorPrompts.parseQuestion(mapper, r.text()), meta(r));
        });
    }

    @Override
    public AiResult<GradeResult> grade(GradeRequest request) {
        return withRetry(() -> {
            RawResult r = call(TutorPrompts.GRADE_SYSTEM, TutorPrompts.gradeUser(request), TutorPrompts.GRADE_SCHEMA, "tutor_grade");
            return new AiResult<>(TutorPrompts.parseGrade(mapper, r.text()), meta(r));
        });
    }

    private AiCall meta(RawResult r) {
        return new AiCall(providerName(), cfg.model(), false, r.inputTokens(), r.outputTokens());
    }

    private <T> T withRetry(Supplier<T> op) {
        if (!isConfigured()) throw new AiException(AiException.Kind.NOT_CONFIGURED, providerName() + " chưa có khoá API");
        AiException last = null;
        long started = System.nanoTime();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return op.get();
            } catch (AiException e) {
                last = e;
                boolean again = e.kind() == AiException.Kind.RETRYABLE
                    || (e.kind() == AiException.Kind.BAD_OUTPUT && attempt < 2);
                log.warn("{} lỗi lần {} ({}): {}", providerName(), attempt, e.kind(), e.getMessage());
                // Giới hạn tổng thời gian: đã quá 90 giây thì không thử lại nữa (tránh người dùng chờ quá lâu).
                boolean overBudget = java.util.concurrent.TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started) > RETRY_BUDGET_SECONDS;
                if (!again || attempt == maxAttempts || overBudget) break;
                // Lùi dần 1,5 s rồi 4 s (hoặc theo retry-after, tối đa 5 s) để model quá tải kịp hồi lại.
                sleep(e.retryAfterMillis() > 0 ? Math.min(e.retryAfterMillis(), 5000) : (attempt == 1 ? 1500 : 4000));
            }
        }
        throw last;
    }

    /** Gửi POST JSON và đổi mọi lỗi mạng/HTTP thành AiException. */
    protected JsonNode post(String uri, Map<String, String> headers, Object body) {
        try {
            return http.post().uri(uri)
                .headers(h -> headers.forEach(h::set))
                .body(body)
                .retrieve()
                .body(JsonNode.class);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            String detail = shorten(e.getResponseBodyAsString());
            // 429 vì hết tiền/hết hạn mức tài khoản (OpenAI: insufficient_quota) thì thử lại vô ích: chuyển dự phòng ngay.
            if (status == 429 && isOutOfCredit(detail)) {
                throw new AiException(AiException.Kind.OUT_OF_QUOTA, providerName() + " hết tiền/hạn mức tài khoản: " + detail, 0, e);
            }
            if (status == 429 || status >= 500) {
                long retryAfter = parseRetryAfter(e.getResponseHeaders() == null ? null : e.getResponseHeaders().getFirst("retry-after"));
                throw new AiException(AiException.Kind.RETRYABLE, providerName() + " HTTP " + status + ": " + detail, retryAfter, e);
            }
            throw new AiException(AiException.Kind.REJECTED, providerName() + " HTTP " + status + ": " + detail, 0, e);
        } catch (ResourceAccessException e) {
            throw new AiException(AiException.Kind.RETRYABLE, providerName() + " không kết nối được hoặc quá thời gian chờ", 0, e);
        }
    }

    static boolean isOutOfCredit(String body) {
        String b = body.toLowerCase();
        return b.contains("insufficient_quota") || b.contains("credit_balance") || b.contains("no credits remaining")
            || b.contains("billing") || b.contains("exceeded your current quota");
    }

    private static long parseRetryAfter(String v) {
        if (v == null) return 0;
        try { return (long) (Double.parseDouble(v.trim()) * 1000); } catch (NumberFormatException e) { return 0; }
    }

    private static String shorten(String s) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > 300 ? t.substring(0, 300) + "…" : t;
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
