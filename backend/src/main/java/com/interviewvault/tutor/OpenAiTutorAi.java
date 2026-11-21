package com.interviewvault.tutor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Model chính: OpenAI (mặc định GPT 6.2 Sol, mức suy luận medium) qua Responses API,
 * trả JSON theo schema (structured outputs, strict). Không lưu hội thoại phía OpenAI (store=false).
 */
public class OpenAiTutorAi extends HttpTutorAi {

    public OpenAiTutorAi(TutorProperties.Provider cfg, ObjectMapper mapper) {
        super(cfg, mapper);
    }

    @Override
    protected String providerName() {
        return "openai";
    }

    @Override
    protected RawResult call(String system, String user, Map<String, Object> schema, String schemaName) {
        Map<String, Object> format = new LinkedHashMap<>();
        format.put("type", "json_schema");
        format.put("name", schemaName);
        format.put("schema", schema);
        format.put("strict", true);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.model());
        body.put("instructions", system);
        body.put("input", user);
        if (cfg.reasoningEffort() != null && !cfg.reasoningEffort().isBlank()) {
            body.put("reasoning", Map.of("effort", cfg.reasoningEffort()));
        }
        body.put("text", Map.of("format", format));
        body.put("max_output_tokens", cfg.maxOutputTokens() > 0 ? cfg.maxOutputTokens() : 16000);
        body.put("store", false);

        JsonNode res = post("/responses", Map.of("Authorization", "Bearer " + cfg.apiKey()), body);

        StringBuilder text = new StringBuilder();
        for (JsonNode item : res.path("output")) {
            if (!"message".equals(item.path("type").asText())) continue;
            for (JsonNode c : item.path("content")) {
                String type = c.path("type").asText();
                if ("refusal".equals(type)) {
                    throw new AiException(AiException.Kind.REFUSED, "OpenAI từ chối trả lời");
                }
                if ("output_text".equals(type)) text.append(c.path("text").asText());
            }
        }
        String status = res.path("status").asText("");
        if (!"completed".equals(status) && text.isEmpty()) {
            String reason = res.path("incomplete_details").path("reason").asText(status);
            throw new AiException(AiException.Kind.BAD_OUTPUT, "OpenAI chưa trả xong (" + reason + ")");
        }
        JsonNode usage = res.path("usage");
        return new RawResult(text.toString(), usage.path("input_tokens").asInt(0), usage.path("output_tokens").asInt(0));
    }
}
