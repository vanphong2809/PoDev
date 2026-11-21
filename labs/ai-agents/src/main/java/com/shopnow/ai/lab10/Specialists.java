package com.shopnow.ai.lab10;

import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.Tool;
import com.shopnow.ai.common.Llm;
import com.shopnow.ai.lab04.OrderTools;
import com.shopnow.ai.lab06.Agent;
import com.shopnow.ai.lab06.SupportAgentTools;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Lab 10 – Các agent chuyên trách (worker). Mỗi vai trò: prompt hẹp, tool tối thiểu, ngân sách riêng.
 * Worker có context riêng: nó chỉ thấy hợp đồng giao việc, không thấy lịch sử của lead hay của worker khác.
 */
public final class Specialists {

    public enum Role {
        /** Tra đơn và vận chuyển, kết luận tình trạng đơn. */
        ORDER_ANALYST,
        /** Tra chính sách, kết luận quyền lợi của khách. */
        POLICY_EXPERT,
        /** Soạn văn bản gửi khách từ dữ kiện đã có; không có tool. */
        CUSTOMER_WRITER,
        /** Tạo yêu cầu hoàn tiền (cần người duyệt). */
        REFUND_OPS,
        /** Tổng hợp kết quả nhiều việc thành báo cáo cho quản lý; không có tool. */
        REPORTER
    }

    /** Hợp đồng giao việc: đủ để worker làm độc lập mà không cần hỏi lại. */
    public record TaskContract(Role role, String objective, String context, String outputFormat, String boundaries) {
        public String render() {
            return """
                    <objective>%s</objective>
                    <context>%s</context>
                    <output_format>%s</output_format>
                    <boundaries>%s</boundaries>""".formatted(objective, context, outputFormat, boundaries);
        }
    }

    private Specialists() {
    }

    public static Agent.ToolHandler lookup(Tool def) {
        return new Agent.ToolHandler() {
            public Tool definition() {
                return def;
            }

            public String run(Map<String, Object> args) {
                return OrderTools.call(def.name(), args);
            }
        };
    }

    public static Agent create(Role role, Agent.Approver approver) {
        String common = "\nChỉ làm đúng việc trong <objective>, trong phạm vi <boundaries>. "
                + "Trả kết quả đúng <output_format>, ngắn gọn (dưới 200 từ), nêu rõ điều gì đã xác minh bằng tool.";
        Agent.Limits limits = new Agent.Limits(6, 0.20, Duration.ofMinutes(2));
        return switch (role) {
            case ORDER_ANALYST -> new Agent(Llm.FAST_MODEL,
                    "Bạn là chuyên viên tra cứu đơn hàng của ShopNow." + common,
                    List.of(lookup(OrderTools.GET_ORDER), lookup(OrderTools.GET_SHIPMENT)), limits, approver)
                    .effort(OutputConfig.Effort.LOW);
            case POLICY_EXPERT -> new Agent(Llm.FAST_MODEL,
                    "Bạn là chuyên viên chính sách của ShopNow. Luôn trích mã mục chính sách." + common,
                    List.of(lookup(OrderTools.SEARCH_POLICY)), limits, approver)
                    .effort(OutputConfig.Effort.LOW);
            case CUSTOMER_WRITER -> new Agent(Llm.MODEL,
                    "Bạn soạn văn bản gửi khách của ShopNow: ấm áp, đúng dữ kiện, không hứa số tiền hay thời hạn hoàn tiền."
                            + common, List.of(), limits, approver)
                    .effort(OutputConfig.Effort.LOW);
            case REFUND_OPS -> new Agent(Llm.MODEL,
                    "Bạn là chuyên viên tạo yêu cầu hoàn tiền. Chỉ tạo khi dữ kiện trong <context> cho thấy khách đủ "
                            + "điều kiện theo chính sách; nếu không, trả lời KHONG_TAO kèm lý do." + common,
                    List.of(lookup(OrderTools.GET_ORDER), SupportAgentTools.CREATE_REFUND), limits, approver);
            case REPORTER -> new Agent(Llm.MODEL,
                    "Bạn viết báo cáo vận hành cho trưởng bộ phận CSKH: số liệu, nguyên nhân, việc cần quyết định."
                            + common, List.of(), limits, approver)
                    .effort(OutputConfig.Effort.LOW);
        };
    }
}
