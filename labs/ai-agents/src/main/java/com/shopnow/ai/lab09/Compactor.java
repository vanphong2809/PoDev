package com.shopnow.ai.lab09;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.shopnow.ai.common.Llm;

import java.util.ArrayList;
import java.util.List;

/**
 * Lab 09 – Compaction phía client: khi lịch sử hội thoại vượt ngưỡng, tóm tắt TOÀN BỘ thành một bản ghi có cấu trúc
 * rồi bắt đầu lịch sử mới chỉ gồm bản tóm tắt. Thay cả lịch sử (không giữ lại các lượt cũ kèm thinking) là dạng
 * compaction an toàn với kiểm tra "lịch sử chỉ nối thêm" của các model mới.
 */
public final class Compactor {

    public record Turn(String role, String text) {
    }

    /** Bản tóm tắt có khung cố định: nói rõ phải giữ lại gì để không mất thông tin quan trọng. */
    public record CaseSummary(
            @JsonPropertyDescription("Sự thật đã xác minh từ hệ thống: mã đơn, trạng thái, số tiền, ngày") List<String> verifiedFacts,
            @JsonPropertyDescription("Quyết định đã đưa ra và lý do") List<String> decisions,
            @JsonPropertyDescription("Hành động đã thực hiện (tool có tác dụng phụ), kèm mã tham chiếu") List<String> actionsTaken,
            @JsonPropertyDescription("Việc còn dang dở, câu hỏi chưa trả lời") List<String> openItems,
            @JsonPropertyDescription("Mong muốn và ràng buộc của khách") List<String> customerPreferences) {

        public String render() {
            return """
                    <case_summary>
                    Sự thật đã xác minh: %s
                    Quyết định: %s
                    Đã thực hiện: %s
                    Còn dang dở: %s
                    Mong muốn của khách: %s
                    </case_summary>""".formatted(verifiedFacts, decisions, actionsTaken, openItems, customerPreferences);
        }
    }

    private final int maxChars;

    /** Ngưỡng theo ký tự cho gọn; production nên đếm token bằng API count_tokens. */
    public Compactor(int maxChars) {
        this.maxChars = maxChars;
    }

    public boolean needsCompaction(List<Turn> history) {
        return history.stream().mapToInt(t -> t.text().length()).sum() > maxChars;
    }

    public List<Turn> compact(List<Turn> history) {
        StringBuilder transcript = new StringBuilder();
        history.forEach(t -> transcript.append(t.role()).append(": ").append(t.text()).append('\n'));
        CaseSummary summary = Llm.structured(CaseSummary.class, Llm.FAST_MODEL, """
                Tóm tắt hội thoại CSKH để một agent khác tiếp tục xử lý mà không cần đọc lại.
                Giữ nguyên mã đơn, số tiền, ngày, mã yêu cầu. Không thêm điều không có trong hội thoại.
                Bỏ lời chào hỏi và nội dung lặp lại.""", "<transcript>\n" + transcript + "</transcript>");
        List<Turn> fresh = new ArrayList<>();
        fresh.add(new Turn("user", "Tóm tắt phần hội thoại trước:\n" + summary.render()));
        return fresh;
    }
}
