package com.shopnow.ai.common;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StructuredMessageCreateParams;
import com.anthropic.models.messages.TextBlockParam;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Điểm truy cập chung tới LLM cho mọi bài lab.
 *
 * <p>Chỉ tạo MỘT client cho cả ứng dụng: client giữ connection pool và thread pool,
 * dùng chung thì rẻ hơn tạo mới mỗi request.
 */
public final class Llm {

    /** Model mặc định cho việc cần suy luận tốt; đổi bằng biến môi trường SHOPNOW_MODEL. */
    public static final String MODEL = env("SHOPNOW_MODEL", "claude-opus-5-5");

    /** Model nhỏ, rẻ, nhanh cho việc đơn giản (phân loại, trích xuất); đổi bằng SHOPNOW_FAST_MODEL. */
    public static final String FAST_MODEL = env("SHOPNOW_FAST_MODEL", "claude-haiku-5-5");

    private static volatile AnthropicClient client;

    private Llm() {
    }

    /** Client dùng chung: đọc ANTHROPIC_API_KEY từ môi trường, retry 3 lần, timeout 2 phút. */
    public static AnthropicClient client() {
        if (client == null) {
            synchronized (Llm.class) {
                if (client == null) {
                    client = AnthropicOkHttpClient.builder()
                            .fromEnv()
                            .maxRetries(3)                    // mặc định của SDK là 2
                            .timeout(Duration.ofMinutes(2))   // mặc định 10 phút: quá dài cho API đồng bộ
                            .build();
                }
            }
        }
        return client;
    }

    /** Ghép mọi khối text của câu trả lời; bỏ qua khối thinking và tool_use. */
    public static String text(Message message) {
        return message.content().stream()
                .flatMap(block -> block.text().stream())
                .map(textBlock -> textBlock.text())
                .collect(Collectors.joining("\n"));
    }

    /** Thêm một lượt trả lời (chỉ text) của assistant vào lịch sử hội thoại đang dựng. */
    public static MessageCreateParams.Builder appendAssistantText(MessageCreateParams.Builder builder, String text) {
        return builder.addAssistantMessageOfContentBlockParams(List.of(
                ContentBlockParam.ofText(TextBlockParam.builder().text(text).build())));
    }

    /** Gọi một lần, không tool: trả về text. Dùng cho các bước workflow đơn giản. */
    public static String ask(String model, OutputConfig.Effort effort, String system, String user) {
        Message response = client().messages().create(MessageCreateParams.builder()
                .model(model)
                .maxTokens(4096L)
                .system(system)
                .outputConfig(OutputConfig.builder().effort(effort).build())
                .addUserMessage(user)
                .build());
        return text(response);
    }

    /** Gọi một lần với structured output: trả về object Java có kiểu theo record/class {@code type}. */
    public static <T> T structured(Class<T> type, String model, String system, String user) {
        StructuredMessageCreateParams<T> params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(4096L)
                .system(system)
                .outputConfig(type)
                .addUserMessage(user)
                .build();
        return client().messages().create(params).content().stream()
                .flatMap(block -> block.text().stream())
                .map(typed -> typed.text())
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Model không trả về kết quả có cấu trúc"));
    }

    static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
