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

    /**
     * Dựng AI theo {@code app.tutor.providers}: 1 nhà cung cấp → dùng thẳng; 2 → model chính + dự phòng.
     * Chỉ dùng Gemini và có {@code gemini.fallback-model} → model chính Gemini + dự phòng là model Gemini đó.
     * Khi có dự phòng, model chính chỉ gọi 1 lần (không thử lại) để lỗi/quá giờ là chuyển ngay.
     */
    static TutorAi build(TutorProperties props, ObjectMapper mapper, Clock clock) {
        if (props.stub()) {
            log.warn("Luyện tự luận với AI đang dùng AI GIẢ (TUTOR_AI_STUB=true) — chỉ dùng khi thử nghiệm");
            return new StubTutorAi();
        }
        List<String> names = props.providers() == null || props.providers().isEmpty() ? List.of("gemini") : props.providers();
        if (names.size() > 2) throw new IllegalStateException("app.tutor.providers tối đa 2 nhà cung cấp");
        List<HttpTutorAi> chain = new ArrayList<>();
        List<String> desc = new ArrayList<>();
        for (String raw : names) {
            String name = raw.trim().toLowerCase(Locale.ROOT);
            switch (name) {
                case "gemini" -> add(chain, desc, new GeminiTutorAi(props.gemini(), mapper), props.gemini());
                case "openai" -> add(chain, desc, new OpenAiTutorAi(props.openai(), mapper), props.openai());
                default -> throw new IllegalStateException("app.tutor.providers không hỗ trợ: " + raw + " (dùng gemini hoặc openai)");
            }
        }
        if (chain.size() == 1 && "gemini".equals(names.get(0).trim().toLowerCase(Locale.ROOT)) && props.gemini().hasFallback()) {
            TutorProperties.Provider fb = props.gemini().forFallback();
            add(chain, desc, new GeminiTutorAi(fb, mapper), fb);
        }
        log.info("Luyện tự luận với AI: model chính {}{}", desc.get(0), chain.size() > 1 ? ", dự phòng " + desc.get(1) : ", không có dự phòng");
        if (chain.size() == 1) return chain.get(0);
        return new FailoverTutorAi(chain.get(0).singleAttempt(), chain.get(1), props.breakerThreshold(), props.breakerOpen(), clock);
    }

    private static void add(List<HttpTutorAi> chain, List<String> desc, HttpTutorAi ai, TutorProperties.Provider cfg) {
        chain.add(ai);
        desc.add(cfg.model() + " (" + (ai.isConfigured() ? "có khoá" : "CHƯA có khoá") + ")");
    }
}
