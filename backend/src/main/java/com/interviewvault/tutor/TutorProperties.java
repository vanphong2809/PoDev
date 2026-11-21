package com.interviewvault.tutor;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Cấu hình Ôn tập với AI (prefix {@code app.tutor}). Khoá API chỉ đọc từ biến môi trường, không ghi log.
 * {@code providers}: thứ tự nhà cung cấp dùng (phần tử đầu là model chính, phần tử thứ hai là dự phòng),
 * ví dụ {@code gemini} hoặc {@code openai,gemini}.
 * {@code stub=true} dùng AI giả để chạy thử luồng trên máy dev khi chưa có khoá; production luôn để false.
 */
@ConfigurationProperties(prefix = "app.tutor")
public record TutorProperties(List<String> providers, Provider openai, Provider gemini, int dailyLimit, int passScore,
                              int breakerThreshold, Duration breakerOpen, boolean stub) {

    /** {@code reasoningEffort} chỉ dùng cho OpenAI. */
    public record Provider(String apiKey, String model, String baseUrl, String reasoningEffort,
                           Duration timeout, int maxOutputTokens) {
        public boolean configured() {
            return apiKey != null && !apiKey.isBlank() && model != null && !model.isBlank();
        }
    }
}
