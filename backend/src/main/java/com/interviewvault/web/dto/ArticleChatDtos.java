package com.interviewvault.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** DTO cho Hỏi đáp AI theo bài viết. Lịch sử hội thoại do trình duyệt giữ và gửi kèm mỗi lượt. */
public final class ArticleChatDtos {

    private ArticleChatDtos() {}

    public record ModelOption(String id, String label, String note) {}

    /** Model chọn được, model mặc định, có tra cứu web không và lượt AI còn lại hôm nay. */
    public record ChatOptions(List<ModelOption> models, String defaultModel, boolean webSearchAvailable, TutorDtos.QuotaView quota) {}

    public record HistoryItem(
        @NotBlank @Pattern(regexp = "user|model", message = "role phải là user hoặc model") String role,
        @NotBlank @Size(max = 12000, message = "Tin nhắn trong lịch sử quá dài") String text) {}

    public record AskRequest(
        @NotBlank(message = "Hãy nhập câu hỏi") @Size(max = 2000, message = "Câu hỏi tối đa 2.000 ký tự") String question,
        @Size(max = 40) String model,
        @Size(max = 40, message = "Lịch sử quá dài") List<@Valid HistoryItem> history,
        boolean webSearch) {}

    public record Source(String title, String url) {}

    /** {@code model}: model thực sự trả lời (khác model đã chọn khi phải dùng dự phòng). */
    public record AskResponse(String answer, String model, String requestedModel, boolean usedFallback, boolean webSearch,
                              List<Source> sources, TutorDtos.QuotaView quota) {}
}
