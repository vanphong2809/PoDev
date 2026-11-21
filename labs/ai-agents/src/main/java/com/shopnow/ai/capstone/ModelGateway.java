package com.shopnow.ai.capstone;

import com.anthropic.errors.InternalServerException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.shopnow.ai.common.CostMeter;
import com.shopnow.ai.common.Llm;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

/**
 * Capstone – Cổng gọi model dùng chung cho mọi agent của một run: công tắc tắt, ngân sách, giới hạn đồng thời,
 * model dự phòng khi quá tải, đếm chi phí theo model. Bản thu nhỏ của "model gateway" ở bài 4.2.
 */
public final class ModelGateway {

    public static final class BudgetExceeded extends RuntimeException {
        BudgetExceeded(String message) {
            super(message);
        }
    }

    public static final class AgentsDisabled extends RuntimeException {
        AgentsDisabled() {
            super("Công tắc SHOPNOW_AGENTS_ENABLED=false: mọi agent đang tắt");
        }
    }

    /** Model chính → model dự phòng khi nhà cung cấp quá tải (sau khi SDK đã retry). */
    private static final Map<String, String> FALLBACK = Map.of("claude-opus-5-5", "claude-sonnet-5-5");

    private final double budgetUsd;
    private final DoubleAdder spentUsd = new DoubleAdder();
    private final Semaphore inFlight;
    private final Map<String, LongAdder> callsByModel = new ConcurrentHashMap<>();
    private final Consumer<String> events;

    public ModelGateway(double budgetUsd, double alreadySpentUsd, int maxConcurrent, Consumer<String> events) {
        this.budgetUsd = budgetUsd;
        this.spentUsd.add(alreadySpentUsd);                 // chạy tiếp ở tiến trình mới: ngân sách vẫn đúng
        this.inFlight = new Semaphore(maxConcurrent);
        this.events = events;
    }

    public static boolean enabled() {
        return !"false".equalsIgnoreCase(System.getenv("SHOPNOW_AGENTS_ENABLED"));
    }

    public Message create(String model, MessageCreateParams params) {
        if (!enabled()) {
            throw new AgentsDisabled();
        }
        if (spentUsd.sum() >= budgetUsd) {
            throw new BudgetExceeded(String.format("Đã dùng $%.3f / ngân sách $%.2f", spentUsd.sum(), budgetUsd));
        }
        acquire();
        try {
            try {
                return record(model, Llm.client().messages().create(params));
            } catch (RateLimitException | InternalServerException e) {
                String fallback = FALLBACK.get(model);
                if (fallback == null) {
                    throw e;
                }
                events.accept("fallback " + model + " → " + fallback + " (" + e.getClass().getSimpleName() + ")");
                return record(fallback, Llm.client().messages().create(params.toBuilder().model(fallback).build()));
            }
        } finally {
            inFlight.release();
        }
    }

    private void acquire() {
        try {
            if (!inFlight.tryAcquire(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Hết chỗ gọi model sau 60 giây chờ (bulkhead)");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private Message record(String model, Message m) {
        spentUsd.add(CostMeter.cost(model, m.usage()));
        callsByModel.computeIfAbsent(model, k -> new LongAdder()).increment();
        return m;
    }

    public double spentUsd() {
        return spentUsd.sum();
    }

    public Map<String, Long> callsByModel() {
        Map<String, Long> out = new ConcurrentHashMap<>();
        callsByModel.forEach((k, v) -> out.put(k, v.sum()));
        return out;
    }
}
