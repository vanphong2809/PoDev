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
        var p = new TutorProperties.Provider("k", "m", "http://localhost", null, Duration.ofSeconds(5), 1000);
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
    void stubWins() {
        assertThat(TutorAiConfig.build(props(List.of("gemini"), true), new ObjectMapper(), Clock.systemUTC())).isInstanceOf(StubTutorAi.class);
    }
}
