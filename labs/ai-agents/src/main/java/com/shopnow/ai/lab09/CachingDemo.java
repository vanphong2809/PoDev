package com.shopnow.ai.lab09;

import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.Usage;
import com.shopnow.ai.common.CostMeter;
import com.shopnow.ai.common.Llm;
import com.shopnow.ai.common.Policies;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Lab 09 – Prompt caching: phần đầu cố định (chỉ dẫn + toàn bộ chính sách) được cache, câu hỏi thay đổi nằm sau.
 * Chạy hai kịch bản: (1) đúng – system cố định; (2) sai – chèn thời gian hiện tại vào system, cache luôn trượt.
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab09.CachingDemo
 */
public class CachingDemo {

    static final String INSTRUCTIONS = """
            Bạn là trợ lý CSKH của ShopNow. Chỉ trả lời dựa trên chính sách bên dưới, trích tên mục.
            Nếu chính sách không đề cập, nói rằng bạn sẽ chuyển nhân viên hỗ trợ.
            """;

    static String knowledge() {
        // toàn bộ chính sách: vài nghìn token, giống hệt nhau giữa các request → đáng cache
        return Policies.DOCS.stream().map(Policies::raw).collect(Collectors.joining("\n\n"));
    }

    static Usage ask(String systemText, String question) {
        Message m = Llm.client().messages().create(MessageCreateParams.builder()
                .model(Llm.MODEL)
                .maxTokens(1024L)
                .systemOfTextBlockParams(List.of(TextBlockParam.builder()
                        .text(systemText)
                        .cacheControl(CacheControlEphemeral.builder().build())   // breakpoint cuối phần cố định
                        .build()))
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                .addUserMessage(question)                                       // phần thay đổi: sau breakpoint
                .build());
        return m.usage();
    }

    static void report(String label, Usage u) {
        System.out.printf("%-34s vào %,6d | đọc cache %,6d | ghi cache %,6d | $%.5f%n", label,
                u.inputTokens(), u.cacheReadInputTokens().orElse(0L), u.cacheCreationInputTokens().orElse(0L),
                CostMeter.cost(Llm.MODEL, u));
    }

    public static void main(String[] args) {
        List<String> questions = List.of(
                "Tai nghe bị rè đổi được không?",
                "Hoàn tiền về thẻ tín dụng mất bao lâu?",
                "Đơn giao trễ 4 ngày thì được gì?");

        System.out.println("== Đúng: system cố định ==");
        String stable = INSTRUCTIONS + knowledge();
        for (String q : questions) {
            report(q, ask(stable, q));        // lần 1 ghi cache, lần 2–3 đọc cache
        }

        System.out.println("\n== Sai: chèn thời gian vào system ==");
        for (String q : questions) {
            String volatileSystem = "Thời gian: " + LocalDateTime.now() + "\n" + stable;   // đổi byte đầu tiên
            report(q, ask(volatileSystem, q)); // mỗi lần đều ghi cache mới, không bao giờ đọc được
        }
    }
}
