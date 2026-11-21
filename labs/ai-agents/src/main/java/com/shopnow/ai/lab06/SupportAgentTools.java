package com.shopnow.ai.lab06;

import com.anthropic.models.messages.Tool;
import com.shopnow.ai.common.ShopNowData;
import com.shopnow.ai.common.ToolSpec;

import java.util.List;
import java.util.Map;

/** Lab 06 – Tool có tác dụng phụ dùng chung cho agent CSKH và các agent chuyên trách (lab10+). */
public final class SupportAgentTools {

    private SupportAgentTools() {
    }

    public static final Agent.ToolHandler CREATE_REFUND = new Agent.ToolHandler() {
        final Tool def = ToolSpec.named("create_refund_request",
                        "Tạo yêu cầu hoàn tiền ở trạng thái CHỜ DUYỆT cho một đơn. Chỉ dùng sau khi đã tra đơn "
                                + "và chính sách cho thấy khách đủ điều kiện. Gọi lại cùng mã đơn không tạo yêu cầu mới.")
                .string("order_id", "Mã đơn, ví dụ A1029")
                .integer("amount_vnd", "Số tiền đề xuất hoàn, đơn vị đồng, không vượt giá trị đơn")
                .string("reason", "Lý do ngắn gọn, ví dụ 'giao trễ 5 ngày, khách huỷ đơn'")
                .build();

        public Tool definition() {
            return def;
        }

        public String run(Map<String, Object> args) {
            long amount = ((Number) args.get("amount_vnd")).longValue();
            var r = ShopNowData.createRefundRequest((String) args.get("order_id"), amount, (String) args.get("reason"));
            return "Đã tạo " + r.id() + " cho đơn " + r.orderId() + ", số tiền " + r.amountVnd()
                    + "đ, trạng thái " + r.status() + ". Bộ phận hoàn tiền sẽ duyệt.";
        }

        public boolean needsApproval() {
            return true;
        }
    };

    public static final Agent.ToolHandler ESCALATE = new Agent.ToolHandler() {
        final Tool def = ToolSpec.named("escalate_to_human",
                        "Chuyển ticket cho nhân viên khi tình huống ngoài chính sách, thiếu thông tin, "
                                + "hoặc khách đe doạ pháp lý.")
                .enumeration("team", "Đội nhận ticket", List.of("CSKH", "HOAN_TIEN", "VAN_CHUYEN", "PHAP_CHE"))
                .string("summary", "Tóm tắt tình huống và việc đã làm, tối đa 50 từ")
                .build();

        public Tool definition() {
            return def;
        }

        public String run(Map<String, Object> args) {
            return "Đã chuyển cho đội " + args.get("team") + ".";
        }
    };

}
