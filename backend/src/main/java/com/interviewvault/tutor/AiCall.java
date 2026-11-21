package com.interviewvault.tutor;

/** Thông tin một lời gọi AI: nhà cung cấp, model, có phải dùng dự phòng không và số token. */
public record AiCall(String provider, String model, boolean usedFallback, int inputTokens, int outputTokens) {
    public AiCall withFallback() {
        return new AiCall(provider, model, true, inputTokens, outputTokens);
    }
}
