package com.shopnow.ai.common;

import com.anthropic.models.messages.Usage;

import java.util.Map;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;

/**
 * Đếm token và quy ra tiền cho mọi lần gọi model, có tính prompt caching.
 *
 * <p>Giá niêm yết USD cho 1 triệu token, tháng 11/2026. Giá thay đổi theo thời gian: kiểm tra lại trang giá
 * trước khi dùng cho báo cáo. Haiku 5.5 có giá này cho prompt tới 100K token.
 * Ghi cache 5 phút = 1,25 lần giá input; đọc cache: Opus/Sonnet 5.5 = 0,05 lần, Haiku 5.5 ≈ 0,1 lần.
 * Trong response của Messages API, {@code input_tokens} KHÔNG gồm token đọc/ghi cache.
 */
public final class CostMeter {

    record Price(double input, double output, double cacheRead, double cacheWrite) {
    }

    private static final Map<String, Price> PRICES = Map.of(
            "claude-opus-5-5", new Price(4.00, 20.00, 0.20, 5.00),
            "claude-sonnet-5-5", new Price(2.00, 10.00, 0.10, 2.50),
            "claude-haiku-5-5", new Price(0.10, 0.50, 0.01, 0.125));

    private final LongAdder calls = new LongAdder();
    private final LongAdder inputTokens = new LongAdder();
    private final LongAdder outputTokens = new LongAdder();
    private final LongAdder cacheReadTokens = new LongAdder();
    private final LongAdder cacheWriteTokens = new LongAdder();
    private final DoubleAdder usd = new DoubleAdder();

    private static Price price(String model) {
        Price p = PRICES.get(model);
        if (p == null) {
            throw new IllegalArgumentException("Chưa có giá cho model " + model);
        }
        return p;
    }

    /** Chi phí USD khi không dùng cache. Output token đã gồm cả token thinking. */
    public static double cost(String model, long input, long output) {
        Price p = price(model);
        return input / 1e6 * p.input() + output / 1e6 * p.output();
    }

    /** Chi phí USD của một response, gồm phần đọc và ghi cache. */
    public static double cost(String model, Usage u) {
        Price p = price(model);
        return u.inputTokens() / 1e6 * p.input()
                + u.outputTokens() / 1e6 * p.output()
                + u.cacheReadInputTokens().orElse(0L) / 1e6 * p.cacheRead()
                + u.cacheCreationInputTokens().orElse(0L) / 1e6 * p.cacheWrite();
    }

    /** Cộng dồn một lần gọi; thread-safe để dùng chung giữa nhiều agent chạy song song. */
    public void record(String model, Usage usage) {
        calls.increment();
        inputTokens.add(usage.inputTokens());
        outputTokens.add(usage.outputTokens());
        cacheReadTokens.add(usage.cacheReadInputTokens().orElse(0L));
        cacheWriteTokens.add(usage.cacheCreationInputTokens().orElse(0L));
        usd.add(cost(model, usage));
    }

    public double totalUsd() {
        return usd.sum();
    }

    public long calls() {
        return calls.sum();
    }

    @Override
    public String toString() {
        return String.format("%d lần gọi | %,d token vào | %,d đọc cache | %,d ghi cache | %,d token ra | $%.4f",
                calls.sum(), inputTokens.sum(), cacheReadTokens.sum(), cacheWriteTokens.sum(),
                outputTokens.sum(), usd.sum());
    }
}
