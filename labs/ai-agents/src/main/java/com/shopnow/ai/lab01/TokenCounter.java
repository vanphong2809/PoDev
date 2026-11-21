package com.shopnow.ai.lab01;

import com.anthropic.models.messages.MessageCountTokensParams;
import com.shopnow.ai.common.Llm;

/**
 * Lab 01 – Đếm token trước khi gửi: so sánh cùng một nội dung viết bằng tiếng Việt và tiếng Anh.
 * Endpoint đếm token không tính phí (có giới hạn số request mỗi phút).
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab01.TokenCounter
 */
public class TokenCounter {

    public static void main(String[] args) {
        String vi = "Đơn hàng của tôi giao trễ năm ngày, tôi muốn huỷ đơn và được hoàn tiền đầy đủ.";
        String en = "My order is five days late, I want to cancel it and get a full refund.";

        long viTokens = count(vi);
        long enTokens = count(en);

        System.out.printf("Tiếng Việt: %3d token cho %d ký tự%n", viTokens, vi.length());
        System.out.printf("Tiếng Anh : %3d token cho %d ký tự%n", enTokens, en.length());
        System.out.printf("Tỉ lệ VI/EN: %.2f%n", (double) viTokens / enTokens);
        // Lưu ý: kết quả gồm cả vài token "khung" của request, nên so sánh văn bản dài sẽ chính xác hơn.
    }

    static long count(String text) {
        return Llm.client().messages().countTokens(
                MessageCountTokensParams.builder()
                        .model(Llm.MODEL)
                        .addUserMessage(text)
                        .build()
        ).inputTokens();
    }
}
