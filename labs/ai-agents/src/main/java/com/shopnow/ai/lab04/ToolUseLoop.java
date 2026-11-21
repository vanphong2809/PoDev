package com.shopnow.ai.lab04;

import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUseBlock;
import com.fasterxml.jackson.core.type.TypeReference;
import com.shopnow.ai.common.CostMeter;
import com.shopnow.ai.common.Llm;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Lab 04 – Vòng tool use tự viết: model yêu cầu tool → code thực thi → gửi kết quả → model trả lời.
 * Model KHÔNG tự chạy tool; nó chỉ sinh ra yêu cầu có cấu trúc, code của bạn quyết định chạy hay không.
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab04.ToolUseLoop
 */
public class ToolUseLoop {

    static final String SYSTEM = """
            Bạn là trợ lý CSKH của ShopNow, trả lời bằng tiếng Việt, ngắn gọn, lịch sự.
            Dùng tool để tra đơn hàng, vận chuyển và chính sách; không đoán thông tin có thể tra được.
            Khi nêu quyền lợi của khách, trích mã mục chính sách trong ngoặc vuông, ví dụ [giao-hang#giao-trễ].
            Không hứa số tiền hoặc thời điểm hoàn tiền cụ thể.""";

    static final int MAX_STEPS = 6;

    private final CostMeter meter = new CostMeter();

    public String run(String userText) {
        MessageCreateParams.Builder conversation = MessageCreateParams.builder()
                .model(Llm.MODEL)
                .maxTokens(4096L)
                .system(SYSTEM)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                .addUserMessage(userText);
        OrderTools.ALL.forEach(conversation::addTool);          // khai báo đủ tool ngay từ đầu, không đổi giữa chừng

        for (int step = 1; step <= MAX_STEPS; step++) {
            Message response = Llm.client().messages().create(conversation.build());
            meter.record(Llm.MODEL, response.usage());
            conversation.addMessage(response);                   // nối NGUYÊN response (gồm thinking, tool_use)

            if (!StopReason.TOOL_USE.equals(response.stopReason().orElse(null))) {
                System.out.println("  [xong sau " + step + " lượt gọi model | " + meter + "]");
                return Llm.text(response);
            }

            List<ToolUseBlock> calls = response.content().stream()
                    .flatMap(block -> block.toolUse().stream())
                    .toList();
            // mọi tool_result của một lượt phải nằm chung MỘT user message, đúng tool_use_id
            conversation.addUserMessageOfContentBlockParams(executeAll(calls));
        }
        throw new IllegalStateException("Vượt " + MAX_STEPS + " lượt mà model chưa trả lời xong");
    }

    /** Model có thể yêu cầu nhiều tool trong một lượt: chạy song song trên virtual thread, giữ đúng thứ tự. */
    static List<ContentBlockParam> executeAll(List<ToolUseBlock> calls) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<ToolResultBlockParam>> futures = calls.stream()
                    .map(call -> pool.submit(() -> execute(call)))
                    .toList();
            return futures.stream()
                    .map(f -> ContentBlockParam.ofToolResult(join(f)))
                    .toList();
        }
    }

    static ToolResultBlockParam execute(ToolUseBlock call) {
        Map<String, Object> args = call._input().convert(new TypeReference<Map<String, Object>>() { });
        System.out.println("  -> " + call.name() + " " + args);
        try {
            String output = OrderTools.call(call.name(), args == null ? Map.of() : args);
            return ToolResultBlockParam.builder().toolUseId(call.id()).content(output).build();
        } catch (IllegalArgumentException e) {
            // lỗi nghiệp vụ: báo cho model bằng is_error để nó tự sửa (hỏi lại khách, đổi tham số)
            System.out.println("     lỗi: " + e.getMessage());
            return ToolResultBlockParam.builder().toolUseId(call.id()).content(e.getMessage()).isError(true).build();
        }
    }

    private static ToolResultBlockParam join(Future<ToolResultBlockParam> f) {
        try {
            return f.get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static void main(String[] args) {
        ToolUseLoop loop = new ToolUseLoop();
        System.out.println(loop.run("Đơn #A1029 hẹn giao 11/11 mà giờ vẫn chưa tới. Tôi có được huỷ và hoàn tiền không?"));
        System.out.println();
        System.out.println(loop.run("Đơn A9999 của tôi đâu rồi?"));   // mã đơn không tồn tại: quan sát is_error
    }
}
