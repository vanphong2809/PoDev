package com.interviewvault.tutor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class TutorAiConfigTest {

    private static TutorProperties props(List<String> providers, boolean stub) {
        var p = new TutorProperties.Provider("k", "m", "http://localhost", null, Duration.ofSeconds(5), 1000, null, null);
        return new TutorProperties(providers, p, p, 100, 70, 3, Duration.ofMinutes(5), stub);
    }

    @Test
    void geminiOnlyUsesGeminiDirectlyWithoutFallback() {
        TutorAi ai = TutorAiConfig.build(props(List.of("gemini"), false), new ObjectMapper(), Clock.systemUTC());
        assertThat(ai).isInstanceOf(GeminiTutorAi.class);
    }

    @Test
    void defaultIsGeminiOnly() {
        assertThat(TutorAiConfig.build(props(null, false), new ObjectMapper(), Clock.systemUTC())).isInstanceOf(GeminiTutorAi.class);
    }

    @Test
    void twoProvidersMakeFailover() {
        assertThat(TutorAiConfig.build(props(List.of("openai", "gemini"), false), new ObjectMapper(), Clock.systemUTC()))
            .isInstanceOf(FailoverTutorAi.class);
    }

    @Test
    void unknownProviderFailsFast() {
        assertThatThrownBy(() -> TutorAiConfig.build(props(List.of("foo"), false), new ObjectMapper(), Clock.systemUTC()))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void geminiFallbackModelMakesFailoverButNotWhenSameAsPrimary() {
        var withFb = new TutorProperties.Provider("k", "gemini-4-hydrogen", "http://localhost", null, Duration.ofSeconds(5), 1000, 512, "gemini-3.5-flash-lite");
        var same = new TutorProperties.Provider("k", "gemini-4-hydrogen", "http://localhost", null, Duration.ofSeconds(5), 1000, 512, "gemini-4-hydrogen");
        var base = props(List.of("gemini"), false);
        assertThat(TutorAiConfig.build(new TutorProperties(List.of("gemini"), base.openai(), withFb, 100, 70, 3, Duration.ofMinutes(5), false),
            new ObjectMapper(), Clock.systemUTC())).isInstanceOf(FailoverTutorAi.class);
        assertThat(TutorAiConfig.build(new TutorProperties(List.of("gemini"), base.openai(), same, 100, 70, 3, Duration.ofMinutes(5), false),
            new ObjectMapper(), Clock.systemUTC())).isInstanceOf(GeminiTutorAi.class);
    }

    @Test
    void stubWins() {
        assertThat(TutorAiConfig.build(props(List.of("gemini"), true), new ObjectMapper(), Clock.systemUTC())).isInstanceOf(StubTutorAi.class);
    }
}
