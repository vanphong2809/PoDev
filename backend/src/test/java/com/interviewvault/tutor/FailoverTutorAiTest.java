package com.interviewvault.tutor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class FailoverTutorAiTest {

    /** AI giả: lỗi theo cấu hình hoặc trả kết quả có tên nhà cung cấp. */
    static class FakeAi implements TutorAi {
        final String name;
        boolean configured = true;
        AiException.Kind failWith;
        final AtomicInteger calls = new AtomicInteger();

        FakeAi(String name) { this.name = name; }

        @Override public AiResult<GeneratedQuestion> generateQuestion(QuestionRequest r) { throw new UnsupportedOperationException(); }

        @Override public AiResult<GradeResult> grade(GradeRequest r) {
            calls.incrementAndGet();
            if (failWith != null) throw new AiException(failWith, name + " lỗi");
            return new AiResult<>(new GradeResult(GradeResult.CORRECT, 90, List.of(), List.of(), List.of(), name),
                new AiCall(name, name + "-model", false, 10, 5));
        }

        @Override public boolean isConfigured() { return configured; }
    }

    static class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-21T00:00:00Z");
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId z) { return this; }
        @Override public Instant instant() { return now; }
    }

    private static final GradeRequest REQ = new GradeRequest("Java", "basic", "Q?",
        new TutorReference(List.of("a", "b"), List.of(), List.of(), "m"), "trả lời", 1);

    @Test
    void usesPrimaryWhenHealthy() {
        FakeAi gpt = new FakeAi("openai"), gem = new FakeAi("gemini");
        var r = new FailoverTutorAi(gpt, gem, 3, Duration.ofMinutes(5), new MutableClock()).grade(REQ);
        assertThat(r.call().provider()).isEqualTo("openai");
        assertThat(r.call().usedFallback()).isFalse();
        assertThat(gem.calls).hasValue(0);
    }

    @Test
    void fallsBackToGeminiOnEveryKindOfPrimaryError() {
        for (AiException.Kind k : List.of(AiException.Kind.RETRYABLE, AiException.Kind.BAD_OUTPUT,
                AiException.Kind.REFUSED, AiException.Kind.REJECTED)) {
            FakeAi gpt = new FakeAi("openai"), gem = new FakeAi("gemini");
            gpt.failWith = k;
            var r = new FailoverTutorAi(gpt, gem, 3, Duration.ofMinutes(5), new MutableClock()).grade(REQ);
            assertThat(r.call().provider()).as(k.name()).isEqualTo("gemini");
            assertThat(r.call().usedFallback()).isTrue();
        }
    }

    @Test
    void usesGeminiWhenOpenAiKeyMissing() {
        FakeAi gpt = new FakeAi("openai"), gem = new FakeAi("gemini");
        gpt.configured = false;
        var r = new FailoverTutorAi(gpt, gem, 3, Duration.ofMinutes(5), new MutableClock()).grade(REQ);
        assertThat(r.call().provider()).isEqualTo("gemini");
        assertThat(gpt.calls).hasValue(0);
    }

    @Test
    void circuitBreakerSkipsPrimaryAfterRepeatedFailuresThenRetries() {
        FakeAi gpt = new FakeAi("openai"), gem = new FakeAi("gemini");
        MutableClock clock = new MutableClock();
        FailoverTutorAi ai = new FailoverTutorAi(gpt, gem, 3, Duration.ofMinutes(5), clock);
        gpt.failWith = AiException.Kind.RETRYABLE;
        for (int i = 0; i < 3; i++) ai.grade(REQ);
        assertThat(gpt.calls).hasValue(3);
        assertThat(ai.breakerOpen()).isTrue();

        ai.grade(REQ); // mạch mở: không gọi GPT nữa
        assertThat(gpt.calls).hasValue(3);

        clock.now = clock.now.plus(Duration.ofMinutes(6)); // hết thời gian mở → thử lại GPT
        gpt.failWith = null;
        var r = ai.grade(REQ);
        assertThat(r.call().provider()).isEqualTo("openai");
        assertThat(ai.breakerOpen()).isFalse();
    }

    @Test
    void bothFailingPropagatesError() {
        FakeAi gpt = new FakeAi("openai"), gem = new FakeAi("gemini");
        gpt.failWith = AiException.Kind.RETRYABLE;
        gem.failWith = AiException.Kind.RETRYABLE;
        assertThatThrownBy(() -> new FailoverTutorAi(gpt, gem, 3, Duration.ofMinutes(5), new MutableClock()).grade(REQ))
            .isInstanceOf(AiException.class);
    }

    @Test
    void notConfiguredAtAll() {
        FakeAi gpt = new FakeAi("openai"), gem = new FakeAi("gemini");
        gpt.configured = false;
        gem.configured = false;
        FailoverTutorAi ai = new FailoverTutorAi(gpt, gem, 3, Duration.ofMinutes(5), new MutableClock());
        assertThat(ai.isConfigured()).isFalse();
        assertThatThrownBy(() -> ai.grade(REQ)).isInstanceOfSatisfying(AiException.class,
            e -> assertThat(e.kind()).isEqualTo(AiException.Kind.NOT_CONFIGURED));
    }
}
