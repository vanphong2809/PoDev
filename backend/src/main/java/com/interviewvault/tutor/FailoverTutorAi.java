package com.interviewvault.tutor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gọi model chính; khi lỗi (đã thử lại bên trong) thì chuyển sang model dự phòng.
 * Ngắt mạch: model chính lỗi liên tiếp {@code threshold} lần thì bỏ qua nó trong {@code openFor},
 * hết thời gian đó cho thử lại một lần (thành công thì đóng mạch).
 */
public class FailoverTutorAi implements TutorAi {

    private static final Logger log = LoggerFactory.getLogger(FailoverTutorAi.class);

    private final TutorAi primary;
    private final TutorAi fallback;
    private final int threshold;
    private final Duration openFor;
    private final Clock clock;
    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicReference<Instant> openUntil = new AtomicReference<>(Instant.EPOCH);

    public FailoverTutorAi(TutorAi primary, TutorAi fallback, int threshold, Duration openFor, Clock clock) {
        this.primary = primary;
        this.fallback = fallback;
        this.threshold = Math.max(1, threshold);
        this.openFor = openFor == null ? Duration.ofMinutes(5) : openFor;
        this.clock = clock;
    }

    @Override
    public AiResult<GeneratedQuestion> generateQuestion(QuestionRequest request) {
        return run(ai -> ai.generateQuestion(request));
    }

    @Override
    public AiResult<GradeResult> grade(GradeRequest request) {
        return run(ai -> ai.grade(request));
    }

    @Override
    public boolean isConfigured() {
        return primary.isConfigured() || fallback.isConfigured();
    }

    /** Ngắt mạch đang mở (đang bỏ qua model chính). */
    public boolean breakerOpen() {
        return clock.instant().isBefore(openUntil.get());
    }

    private <T> AiResult<T> run(Function<TutorAi, AiResult<T>> op) {
        AiException primaryError = null;
        if (primary.isConfigured() && !breakerOpen()) {
            try {
                AiResult<T> r = op.apply(primary);
                failures.set(0);
                return r;
            } catch (AiException e) {
                primaryError = e;
                int n = failures.incrementAndGet();
                if (n >= threshold) {
                    openUntil.set(clock.instant().plus(openFor));
                    failures.set(0);
                    log.warn("Model chính lỗi {} lần liên tiếp, chuyển hẳn sang dự phòng trong {}", n, openFor);
                }
            }
        }
        if (!fallback.isConfigured()) {
            throw primaryError != null ? primaryError
                : new AiException(AiException.Kind.NOT_CONFIGURED, "Chưa cấu hình khoá API cho model AI");
        }
        AiResult<T> r = op.apply(fallback);
        return new AiResult<>(r.value(), r.call().withFallback());
    }
}
