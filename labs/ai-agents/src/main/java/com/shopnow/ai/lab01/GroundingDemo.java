package com.shopnow.ai.lab01;

import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.shopnow.ai.common.Llm;

/**
 * Lab 01 – Hallucination và cách "neo" câu trả lời vào tài liệu (grounding).
 *
 * <p>Hỏi cùng một câu về chính sách nội bộ của ShopNow hai lần:
 * (1) không đưa tài liệu – model không thể biết, dễ bịa ra một con số nghe hợp lý;
 * (2) đưa tài liệu và cho phép trả lời "không có thông tin".
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab01.GroundingDemo
 */
public class GroundingDemo {

    static final String QUESTION = "Mua tai nghe ở ShopNow được đổi trả trong bao nhiêu ngày? Có mất phí không?";

    static final String POLICY = """
            <policy name="doi-tra" version="2026-10">
            - Hàng thời trang: đổi trả trong 30 ngày, miễn phí lần đầu.
            - Hàng điện tử (điện thoại, tai nghe, laptop): đổi trả trong 7 ngày nếu lỗi nhà sản xuất;
              phí kiểm định 50.000đ nếu không phát hiện lỗi.
            - Hàng đã kích hoạt bảo hành điện tử: chỉ bảo hành, không đổi trả.
            </policy>""";

    public static void main(String[] args) {
        System.out.println("=== 1) Không có tài liệu ===");
        System.out.println(ask("Bạn là trợ lý CSKH của ShopNow.", QUESTION));

        System.out.println("\n=== 2) Có tài liệu, được phép nói không biết ===");
        String grounded = """
                Bạn là trợ lý CSKH của ShopNow. Chỉ trả lời dựa trên chính sách trong thẻ <policy>.
                Nếu chính sách không nói tới điều khách hỏi, trả lời đúng câu:
                "Mình chưa có thông tin này, mình chuyển bạn tới nhân viên hỗ trợ."
                """ + POLICY;
        System.out.println(ask(grounded, QUESTION));
    }

    static String ask(String system, String question) {
        Message response = Llm.client().messages().create(MessageCreateParams.builder()
                .model(Llm.MODEL)
                .maxTokens(1024L)
                .system(system)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                .addUserMessage(question)
                .build());
        return Llm.text(response);
    }
}
