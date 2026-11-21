package com.shopnow.ai.lab02;

import com.anthropic.core.http.StreamResponse;
import com.anthropic.helpers.MessageAccumulator;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.RawMessageStreamEvent;
import com.shopnow.ai.common.Llm;

/**
 * Lab 02 – Streaming: in từng mảnh chữ ngay khi model sinh ra, đo thời gian tới token đầu tiên (TTFT)
 * và vẫn lấy được Message đầy đủ (kèm usage) nhờ MessageAccumulator.
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab02.StreamingReply
 */
public class StreamingReply {

    public static void main(String[] args) {
        MessageCreateParams params = MessageCreateParams.builder()
                .model(Llm.MODEL)
                .maxTokens(4096L)
                .system("Bạn là trợ lý CSKH của ShopNow. Viết email xin lỗi lịch sự, dưới 150 từ.")
                .addUserMessage("Khách hàng Lan, đơn #A1029 giao trễ 3 ngày vì kho Bình Dương quá tải dịp 11/11. "
                        + "Tặng mã FREESHIP cho đơn sau.")
                .build();

        MessageAccumulator accumulator = MessageAccumulator.create();
        long start = System.nanoTime();
        long[] firstTokenAt = {0};

        try (StreamResponse<RawMessageStreamEvent> stream = Llm.client().messages().createStreaming(params)) {
            stream.stream()
                    .peek(accumulator::accumulate)                          // gom lại thành Message đầy đủ
                    .flatMap(event -> event.contentBlockDelta().stream())
                    .flatMap(delta -> delta.delta().text().stream())
                    .forEach(textDelta -> {
                        if (firstTokenAt[0] == 0) {
                            firstTokenAt[0] = System.nanoTime();
                        }
                        System.out.print(textDelta.text());                 // hiện ngay cho người dùng
                    });
        }

        Message message = accumulator.message();
        long end = System.nanoTime();
        System.out.printf("%n%nTTFT: %d ms | tổng: %d ms | %d token ra%n",
                (firstTokenAt[0] - start) / 1_000_000, (end - start) / 1_000_000,
                message.usage().outputTokens());
    }
}
