package com.shopnow.ai.lab02;

import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.shopnow.ai.common.CostMeter;
import com.shopnow.ai.common.Llm;

import java.util.Scanner;

/**
 * Lab 02 – API không giữ trạng thái: muốn "nhớ" hội thoại, client phải gửi lại toàn bộ lịch sử mỗi lượt.
 * Chạy rồi quan sát số token vào tăng dần sau mỗi lượt.
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab02.ChatSession
 */
public class ChatSession {

    private final MessageCreateParams.Builder history;
    private final CostMeter meter = new CostMeter();

    public ChatSession(String system) {
        // system prompt cố định suốt phiên: sửa nó giữa chừng làm mất cache và phá lịch sử
        this.history = MessageCreateParams.builder()
                .model(Llm.MODEL)
                .maxTokens(2048L)
                .system(system)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build());
    }

    public String send(String userText) {
        history.addUserMessage(userText);                       // 1. thêm lượt của người dùng
        Message response = Llm.client().messages().create(history.build()); // 2. gửi TOÀN BỘ lịch sử
        String reply = Llm.text(response);
        Llm.appendAssistantText(history, reply);                // 3. thêm câu trả lời vào lịch sử (chỉ nối thêm)
        meter.record(Llm.MODEL, response.usage());
        System.out.printf("   [lượt này: %d token vào, %d ra | cộng dồn: %s]%n",
                response.usage().inputTokens(), response.usage().outputTokens(), meter);
        return reply;
    }

    public static void main(String[] args) {
        ChatSession chat = new ChatSession("""
                Bạn là trợ lý CSKH của ShopNow, trả lời ngắn gọn bằng tiếng Việt.
                Không hứa hoàn tiền; việc hoàn tiền do nhân viên quyết định.""");
        Scanner in = new Scanner(System.in);
        System.out.println("Gõ câu hỏi (để trống để thoát):");
        while (true) {
            System.out.print("> ");
            String line = in.nextLine();
            if (line.isBlank()) {
                break;
            }
            System.out.println(chat.send(line));
        }
    }
}
