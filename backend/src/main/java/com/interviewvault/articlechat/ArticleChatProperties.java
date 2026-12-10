package com.interviewvault.articlechat;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Cấu hình Hỏi đáp AI theo bài viết (prefix {@code app.article-chat}). Dùng chung khoá và địa chỉ Gemini của
 * {@code app.tutor.gemini}; ở đây chỉ chọn model cho người dùng.
 * {@code models}: danh sách model người dùng chọn được; {@code defaultModel} phải nằm trong danh sách.
 * {@code fallbackModel}: model chuyển sang khi model đã chọn lỗi/quá tải (để trống = không dự phòng).
 * {@code webSearch}: cho phép bật tra cứu Google Search (grounding) — cần tài khoản Gemini có bật thanh toán.
 */
@ConfigurationProperties(prefix = "app.article-chat")
public record ArticleChatProperties(List<Model> models, String defaultModel, String fallbackModel, Duration timeout,
                                    int maxHistory, int maxOutputTokens, boolean webSearch) {

    /** Một model chọn được: mã model Gemini, tên hiển thị và mô tả ngắn. */
    public record Model(String id, String label, String note) {}

    public List<Model> modelsOrEmpty() {
        return models == null ? List.of() : models;
    }

    public boolean allows(String model) {
        return model != null && modelsOrEmpty().stream().anyMatch(m -> m.id().equals(model));
    }

    public String defaultModelOrFirst() {
        if (allows(defaultModel)) return defaultModel;
        return modelsOrEmpty().isEmpty() ? null : modelsOrEmpty().get(0).id();
    }

    public boolean hasFallbackFor(String model) {
        return fallbackModel != null && !fallbackModel.isBlank() && !fallbackModel.trim().equals(model);
    }

    public Duration timeoutOrDefault() {
        return timeout == null ? Duration.ofSeconds(60) : timeout;
    }

    public int maxHistoryOrDefault() {
        return maxHistory > 0 ? maxHistory : 12;
    }
}
