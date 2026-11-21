package com.interviewvault.tutor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Google Gemini qua generateContent, trả JSON theo schema. Có thể giới hạn token suy nghĩ ({@code thinkingBudget}). */
public class GeminiTutorAi extends HttpTutorAi {

    private static final Set<String> BLOCKED = Set.of("SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII");

    public GeminiTutorAi(TutorProperties.Provider cfg, ObjectMapper mapper) {
        super(cfg, mapper);
    }

    @Override
    protected String providerName() {
        return "gemini";
    }

    @Override
    protected RawResult call(String system, String user, Map<String, Object> schema, String schemaName) {
        Map<String, Object> gen = new LinkedHashMap<>();
        gen.put("responseMimeType", "application/json");
        gen.put("responseSchema", TutorPrompts.toGeminiSchema(schema));
        gen.put("maxOutputTokens", cfg.maxOutputTokens() > 0 ? cfg.maxOutputTokens() : 16000);
        if (cfg.thinkingBudget() != null) gen.put("thinkingConfig", Map.of("thinkingBudget", cfg.thinkingBudget()));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("systemInstruction", Map.of("parts", List.of(Map.of("text", system))));
        body.put("contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", user)))));
        body.put("generationConfig", gen);

        JsonNode res = post("/models/" + cfg.model() + ":generateContent", Map.of("x-goog-api-key", cfg.apiKey()), body);

        if (res.path("promptFeedback").hasNonNull("blockReason")) {
            throw new AiException(AiException.Kind.REFUSED, "Gemini chặn yêu cầu: " + res.path("promptFeedback").path("blockReason").asText());
        }
        JsonNode cand = res.path("candidates").path(0);
        String finish = cand.path("finishReason").asText("");
        if (BLOCKED.contains(finish)) {
            throw new AiException(AiException.Kind.REFUSED, "Gemini từ chối trả lời (" + finish + ")");
        }
        StringBuilder text = new StringBuilder();
        for (JsonNode part : cand.path("content").path("parts")) {
            if (part.path("thought").asBoolean(false)) continue;
            text.append(part.path("text").asText(""));
        }
        if (text.isEmpty()) {
            throw new AiException(AiException.Kind.BAD_OUTPUT, "Gemini không trả nội dung (" + finish + ")");
        }
        JsonNode usage = res.path("usageMetadata");
        int out = usage.path("candidatesTokenCount").asInt(0) + usage.path("thoughtsTokenCount").asInt(0);
        return new RawResult(text.toString(), usage.path("promptTokenCount").asInt(0), out);
    }
}
