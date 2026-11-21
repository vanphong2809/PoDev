package com.shopnow.ai.lab06;

import com.anthropic.helpers.BetaToolRunner;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.shopnow.ai.common.Llm;
import com.shopnow.ai.lab04.OrderTools;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Lab 06 – Cùng bài toán nhưng để SDK chạy vòng lặp (tool runner, beta): tool là class có annotation,
 * SDK sinh schema, gọi get() khi model yêu cầu, lặp tới khi model trả lời xong.
 * Ít code hơn, nhưng các giới hạn ngân sách, cổng duyệt, trace phải tự gắn vào (xem Agent.java).
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab06.ToolRunnerDemo
 */
public class ToolRunnerDemo {

    @JsonClassDescription("Tra thông tin một đơn hàng ShopNow theo mã đơn")
    static class GetOrder implements Supplier<String> {
        @JsonPropertyDescription("Mã đơn, ví dụ A1029")
        public String orderId;

        @Override
        public String get() {
            return OrderTools.call("get_order", Map.of("order_id", orderId));
        }
    }

    @JsonClassDescription("Tra hành trình vận chuyển của một đơn hàng ShopNow")
    static class GetShipment implements Supplier<String> {
        @JsonPropertyDescription("Mã đơn, ví dụ A1029")
        public String orderId;

        @Override
        public String get() {
            return OrderTools.call("get_shipment", Map.of("order_id", orderId));
        }
    }

    public static void main(String[] args) {
        BetaToolRunner runner = Llm.client().beta().messages().toolRunner(
                MessageCreateParams.builder()
                        .model(Llm.MODEL)
                        .maxTokens(4096L)
                        .putAdditionalHeader("anthropic-beta", "structured-outputs-2025-11-13")
                        .addTool(GetOrder.class)
                        .addTool(GetShipment.class)
                        .addUserMessage("Đơn A1029 của tôi đang ở đâu, bao giờ tới?")
                        .build());

        for (BetaMessage message : runner) {             // mỗi vòng lặp là một response của model
            message.content().forEach(block -> {
                block.toolUse().ifPresent(t -> System.out.println("  -> " + t.name() + " " + t._input()));
                block.text().ifPresent(t -> System.out.println(t.text()));
            });
        }
    }
}
