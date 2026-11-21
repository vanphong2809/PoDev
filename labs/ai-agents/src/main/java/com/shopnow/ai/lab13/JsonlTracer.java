package com.shopnow.ai.lab13;

import com.anthropic.models.messages.Message;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopnow.ai.common.Llm;
import com.shopnow.ai.lab06.Agent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Lab 13 – Tracing tối giản: mỗi lần gọi model và mỗi lần gọi tool thành một "span" ghi ra file JSON Lines,
 * dùng tên thuộc tính theo OpenTelemetry GenAI semantic conventions (gen_ai.*) để sau này chuyển sang OTel
 * mà không đổi cách đọc. Production: dùng OpenTelemetry SDK (SDK Anthropic Java có tích hợp OTel, đang beta).
 */
public final class JsonlTracer implements Agent.Listener {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path file;
    private final String traceId;
    private final String agentName;
    private final String model;

    public JsonlTracer(Path file, String agentName) {
        this(file, agentName, UUID.randomUUID().toString(), Llm.MODEL);
    }

    /** Dùng chung một traceId cho mọi agent của một run (lead, worker) để xem cả run trên một cây. */
    public JsonlTracer(Path file, String agentName, String traceId, String model) {
        this.file = file;
        this.agentName = agentName;
        this.traceId = traceId;
        this.model = model;
    }

    public String traceId() {
        return traceId;
    }

    @Override
    public void onModelCall(int step, Message r, Duration latency) {
        Map<String, Object> span = base("chat " + model, step, latency);
        span.put("gen_ai.operation.name", "chat");
        span.put("gen_ai.provider.name", "anthropic");
        span.put("gen_ai.request.model", model);
        span.put("gen_ai.usage.input_tokens", r.usage().inputTokens());   // ở đây chưa gồm token cache (khác OTel SDK)
        span.put("gen_ai.usage.output_tokens", r.usage().outputTokens());
        span.put("gen_ai.usage.cache_read.input_tokens", r.usage().cacheReadInputTokens().orElse(0L));
        span.put("gen_ai.response.finish_reasons", String.valueOf(r.stopReason().orElse(null)));
        write(span);
    }

    @Override
    public void onToolCall(int step, String tool, Map<String, Object> args, String output, boolean error,
                           Duration latency) {
        Map<String, Object> span = base("execute_tool " + tool, step, latency);
        span.put("gen_ai.operation.name", "execute_tool");
        span.put("gen_ai.tool.name", tool);
        span.put("tool.args", args);                    // production: che dữ liệu nhạy cảm trước khi ghi
        span.put("tool.output_chars", output.length());
        span.put("error", error);
        write(span);
    }

    private Map<String, Object> base(String name, int step, Duration latency) {
        Map<String, Object> span = new LinkedHashMap<>();
        span.put("trace_id", traceId);
        span.put("name", name);
        span.put("gen_ai.agent.name", agentName);
        span.put("step", step);
        span.put("duration_ms", latency.toMillis());
        return span;
    }

    private synchronized void write(Map<String, Object> span) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, JSON.writeValueAsString(span) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
