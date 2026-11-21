package com.shopnow.ai.lab01;

import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.shopnow.ai.common.CostMeter;
import com.shopnow.ai.common.Llm;

/**
 * Lab 01 – Lần gọi LLM đầu tiên: phân loại một ticket CSKH của ShopNow,
 * in câu trả lời, số token, chi phí và thời gian.
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab01.HelloLlm
 */
public class HelloLlm {

    static final String SYSTEM = """
            Bạn là nhân viên phân loại ticket chăm sóc khách hàng của ShopNow.
            Trả lời đúng MỘT dòng theo mẫu: <nhóm> | <ưu tiên> | <tóm tắt tối đa 15 từ>
            Nhóm: GIAO_HANG, HOAN_TIEN, SAN_PHAM, TAI_KHOAN, KHAC.
            Ưu tiên: CAO, TRUNG_BINH, THAP.""";

    public static void main(String[] args) {
        String ticket = """
                Đơn #A1029 đặt thứ Hai, hẹn giao thứ Tư mà tới giờ (thứ Bảy) vẫn chưa thấy.
                Tôi cần gấp cho sinh nhật con, mai không có thì huỷ đơn và hoàn tiền giúp tôi.""";

        MessageCreateParams params = MessageCreateParams.builder()
                .model(Llm.MODEL)
                .maxTokens(1024L)
                .system(SYSTEM)
                // Việc đơn giản: effort thấp để model nghĩ ít, trả lời nhanh và rẻ
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                .addUserMessage(ticket)
                .build();

        long start = System.nanoTime();
        Message response = Llm.client().messages().create(params);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        long in = response.usage().inputTokens();
        long out = response.usage().outputTokens();
        System.out.println("Trả lời : " + Llm.text(response));
        System.out.println("Dừng vì : " + response.stopReason().map(Object::toString).orElse("?"));
        System.out.printf("Token   : %d vào, %d ra%n", in, out);
        System.out.printf("Chi phí : $%.6f | thời gian %d ms%n", CostMeter.cost(Llm.MODEL, in, out), elapsedMs);
    }
}
