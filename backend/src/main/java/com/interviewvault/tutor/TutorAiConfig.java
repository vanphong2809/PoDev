package com.interviewvault.tutor;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TutorAiConfig {

    private static final Logger log = LoggerFactory.getLogger(TutorAiConfig.class);

    @Bean
    public TutorAi tutorAi(TutorProperties props, ObjectMapper mapper, Clock clock) {
        return build(props, mapper, clock);
    }

    /** Dựng AI theo {@code app.tutor.providers}: 1 nhà cung cấp → dùng thẳng; 2 → model chính + dự phòng. */
    static TutorAi build(TutorProperties props, ObjectMapper mapper, Clock clock) {
        if (props.stub()) {
            log.warn("Ôn tập với AI đang dùng AI GIẢ (TUTOR_AI_STUB=true) — chỉ dùng khi thử nghiệm");
            return new StubTutorAi();
        }
        List<String> names = props.providers() == null || props.providers().isEmpty() ? List.of("gemini") : props.providers();
        List<TutorAi> chain = new ArrayList<>();
        List<String> desc = new ArrayList<>();
        for (String raw : names) {
            String name = raw.trim().toLowerCase(Locale.ROOT);
            HttpTutorAi ai = switch (name) {
                case "gemini" -> new GeminiTutorAi(props.gemini(), mapper);
                case "openai" -> new OpenAiTutorAi(props.openai(), mapper);
                default -> throw new IllegalStateException("app.tutor.providers không hỗ trợ: " + raw + " (dùng gemini hoặc openai)");
            };
            chain.add(ai);
            TutorProperties.Provider cfg = "gemini".equals(name) ? props.gemini() : props.openai();
            desc.add(cfg.model() + " (" + (ai.isConfigured() ? "có khoá" : "CHƯA có khoá") + ")");
        }
        if (chain.size() > 2) throw new IllegalStateException("app.tutor.providers tối đa 2 nhà cung cấp");
        log.info("Ôn tập với AI: model chính {}{}", desc.get(0), chain.size() > 1 ? ", dự phòng " + desc.get(1) : ", không có dự phòng");
        return chain.size() == 1 ? chain.get(0)
            : new FailoverTutorAi(chain.get(0), chain.get(1), props.breakerThreshold(), props.breakerOpen(), clock);
    }
}
