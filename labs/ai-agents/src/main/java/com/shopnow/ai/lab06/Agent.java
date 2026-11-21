package com.shopnow.ai.lab06;

import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUseBlock;
import com.fasterxml.jackson.core.type.TypeReference;
import com.shopnow.ai.common.CostMeter;
import com.shopnow.ai.common.Llm;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;

/**
 * Lab 06 – Một agent tối giản nhưng đủ cho production: vòng lặp model ↔ tool, có giới hạn bước,
 * ngân sách tiền và thời gian, cổng duyệt cho tool có tác dụng phụ, nhật ký (trace) từng bước.
 * Từ Nấc 3 (lab 09+) thêm: prompt caching, chạy tool song song, listener cho tracing.
 * Không dùng framework: mọi quyết định nằm trong một file bạn đọc được.
 */
public final class Agent {

    /** Một tool mà agent được phép dùng. */
    public interface ToolHandler {
        Tool definition();

        String run(Map<String, Object> args);

        /** true nếu tool tạo tác dụng phụ khó đảo ngược (hoàn tiền, gửi email): cần người duyệt. */
        default boolean needsApproval() {
            return false;
        }
    }

    /** Người (hoặc chính sách) quyết định một lời gọi tool rủi ro có được chạy không. */
    public interface Approver {
        boolean approve(String toolName, Map<String, Object> args);
    }

    /** Móc quan sát cho tracing và metric (lab13). Mặc định không làm gì. */
    public interface Listener {
        Listener NONE = new Listener() { };

        default void onModelCall(int step, Message response, Duration latency) {
        }

        default void onToolCall(int step, String tool, Map<String, Object> args, String output,
                                boolean error, Duration latency) {
        }
    }

    public record Limits(int maxSteps, double maxUsd, Duration maxTime) {
        public static Limits defaults() {
            return new Limits(8, 0.50, Duration.ofMinutes(2));
        }
    }

    public enum Outcome { DONE, MAX_STEPS, BUDGET, TIMEOUT, TRUNCATED, REFUSED }

    public record Result(Outcome outcome, String answer, int steps, String cost, double usd, List<String> trace) {
    }

    private final String model;
    private final String system;
    private final Map<String, ToolHandler> tools = new LinkedHashMap<>();
    private final Limits limits;
    private final Approver approver;
    private Listener listener = Listener.NONE;
    private OutputConfig.Effort effort = OutputConfig.Effort.MEDIUM;
    /** Cách gọi model; mặc định gọi thẳng SDK, capstone thay bằng ModelGateway (ngân sách, fallback, bulkhead). */
    private Function<MessageCreateParams, Message> caller = p -> Llm.client().messages().create(p);

    public Agent(String model, String system, List<ToolHandler> tools, Limits limits, Approver approver) {
        this.model = model;
        this.system = system;
        tools.forEach(t -> this.tools.put(t.definition().name(), t));
        this.limits = limits;
        this.approver = approver;
    }

    public Agent listener(Listener listener) {
        this.listener = listener;
        return this;
    }

    public Agent caller(Function<MessageCreateParams, Message> caller) {
        this.caller = caller;
        return this;
    }

    public String model() {
        return model;
    }

    public Agent effort(OutputConfig.Effort effort) {
        this.effort = effort;
        return this;
    }

    public Result run(String task) {
        Instant deadline = Instant.now().plus(limits.maxTime());
        CostMeter meter = new CostMeter();
        List<String> trace = Collections.synchronizedList(new ArrayList<>());

        MessageCreateParams.Builder conversation = MessageCreateParams.builder()
                .model(model)
                .maxTokens(8192L)
                // system cố định + breakpoint cache: tools và system được cache cùng nhau (tools render trước)
                .systemOfTextBlockParams(List.of(TextBlockParam.builder()
                        .text(system)
                        .cacheControl(CacheControlEphemeral.builder().build())
                        .build()))
                // cache tự động cho phần lịch sử đang dài ra
                .cacheControl(CacheControlEphemeral.builder().build())
                .outputConfig(OutputConfig.builder().effort(effort).build())
                .addUserMessage(task);
        tools.values().forEach(t -> conversation.addTool(t.definition()));

        for (int step = 1; ; step++) {
            // --- điều kiện dừng do HỆ THỐNG đặt, kiểm tra trước mỗi lần gọi model
            if (step > limits.maxSteps()) {
                return result(Outcome.MAX_STEPS, "", step - 1, meter, trace);
            }
            if (meter.totalUsd() >= limits.maxUsd()) {
                return result(Outcome.BUDGET, "", step - 1, meter, trace);
            }
            if (Instant.now().isAfter(deadline)) {
                return result(Outcome.TIMEOUT, "", step - 1, meter, trace);
            }

            Instant t0 = Instant.now();
            Message response = caller.apply(conversation.build());
            listener.onModelCall(step, response, Duration.between(t0, Instant.now()));
            meter.record(model, response.usage());
            conversation.addMessage(response);                    // nối NGUYÊN response
            StopReason reason = response.stopReason().orElse(null);

            // --- điều kiện dừng do MODEL quyết định
            if (StopReason.END_TURN.equals(reason)) {
                trace.add(step + ". trả lời cuối");
                return result(Outcome.DONE, Llm.text(response), step, meter, trace);
            }
            if (StopReason.MAX_TOKENS.equals(reason)) {
                return result(Outcome.TRUNCATED, Llm.text(response), step, meter, trace);
            }
            if (StopReason.REFUSAL.equals(reason)) {
                return result(Outcome.REFUSED, "", step, meter, trace);
            }
            if (!StopReason.TOOL_USE.equals(reason)) {
                // pause_turn, model_context_window_exceeded, hoặc lý do mới trong tương lai: không đoán, dừng an toàn
                trace.add(step + ". dừng vì stop_reason=" + reason);
                return result(Outcome.TRUNCATED, Llm.text(response), step, meter, trace);
            }

            // --- stop_reason = tool_use: chạy các tool (song song), gom kết quả vào MỘT user message
            List<ToolUseBlock> calls = response.content().stream().flatMap(b -> b.toolUse().stream()).toList();
            conversation.addUserMessageOfContentBlockParams(executeAll(calls, step, trace));
        }
    }

    private List<ContentBlockParam> executeAll(List<ToolUseBlock> calls, int step, List<String> trace) {
        if (calls.size() == 1) {
            return List.of(ContentBlockParam.ofToolResult(execute(calls.get(0), step, trace)));
        }
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<ToolResultBlockParam>> futures = calls.stream()
                    .map(c -> pool.submit(() -> execute(c, step, trace)))
                    .toList();
            List<ContentBlockParam> out = new ArrayList<>();
            for (Future<ToolResultBlockParam> f : futures) {
                try {
                    out.add(ContentBlockParam.ofToolResult(f.get()));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
            return out;
        }
    }

    private ToolResultBlockParam execute(ToolUseBlock call, int step, List<String> trace) {
        Instant t0 = Instant.now();
        Map<String, Object> args = call._input().convert(new TypeReference<Map<String, Object>>() { });
        if (args == null) {
            args = Map.of();
        }
        ToolHandler handler = tools.get(call.name());
        String output;
        boolean error = false;
        if (handler == null) {
            output = "Tool " + call.name() + " không tồn tại.";
            error = true;
        } else if (handler.needsApproval() && !approve(call.name(), args)) {
            // từ chối không phải lỗi hệ thống: báo cho model để nó chọn hướng khác
            output = "Người duyệt đã TỪ CHỐI lời gọi này. Không thử lại; hãy giải thích cho khách và đề xuất chuyển nhân viên.";
            error = true;
        } else {
            try {
                output = handler.run(args);
            } catch (IllegalArgumentException e) {
                output = e.getMessage();
                error = true;
            }
        }
        listener.onToolCall(step, call.name(), args, output, error, Duration.between(t0, Instant.now()));
        trace.add(step + ". " + call.name() + args + (error ? " -> LỖI: " : " -> ") + abbreviate(output));
        return ToolResultBlockParam.builder().toolUseId(call.id()).content(output).isError(error).build();
    }

    /** Một lúc chỉ một yêu cầu duyệt (người duyệt trên console không trả lời hai câu cùng lúc). */
    private synchronized boolean approve(String tool, Map<String, Object> args) {
        return approver.approve(tool, args);
    }

    private static Result result(Outcome o, String answer, int steps, CostMeter meter, List<String> trace) {
        return new Result(o, answer, steps, meter.toString(), meter.totalUsd(), List.copyOf(trace));
    }

    private static String abbreviate(String s) {
        return s.length() <= 100 ? s : s.substring(0, 100) + "...";
    }
}
