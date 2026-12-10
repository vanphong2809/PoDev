package com.interviewvault.articlechat;

import com.interviewvault.tutor.TutorProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ArticleChatConfig {

    private static final Logger log = LoggerFactory.getLogger(ArticleChatConfig.class);

    @Bean
    public ArticleChatAi articleChatAi(ArticleChatProperties props, TutorProperties tutor) {
        if (tutor.stub()) {
            log.warn("Hỏi đáp AI theo bài viết đang dùng AI GIẢ (TUTOR_AI_STUB=true) — chỉ dùng khi thử nghiệm");
            return new StubArticleChatAi();
        }
        GeminiChatClient client = new GeminiChatClient(tutor.gemini(), props.timeoutOrDefault(), props.maxOutputTokens());
        log.info("Hỏi đáp AI theo bài viết: {} model, mặc định {}, dự phòng {}, tra cứu web {} ({})",
            props.modelsOrEmpty().size(), props.defaultModelOrFirst(), props.fallbackModel(),
            props.webSearch() ? "bật" : "tắt", client.isConfigured() ? "có khoá" : "CHƯA có khoá");
        return client;
    }
}
