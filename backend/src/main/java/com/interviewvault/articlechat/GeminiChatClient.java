package com.interviewvault.articlechat;

import com.fasterxml.jackson.databind.JsonNode;
import com.interviewvault.tutor.AiException;
import com.interviewvault.tutor.TutorProperties;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Gemini generateContent cho hội thoại nhiều lượt (trả văn bản Markdown, không ép JSON).
 * Dùng khoá/địa chỉ của {@code app.tutor.gemini}. Không bao giờ ghi khoá API ra log.
 */
public class GeminiChatClient implements ArticleChatAi {

    private static final Set<String> BLOCKED = Set.of("SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII");

    private final TutorProperties.Provider gemini;
    private final int maxOutputTokens;
    private final RestClient http;

    public GeminiChatClient(TutorProperties.Provider gemini, Duration timeout, int maxOutputTokens) {
        this.gemini = gemini;
        this.maxOutputTokens = maxOutputTokens > 0 ? maxOutputTokens : 8192;
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        rf.setReadTimeout(timeout);
        this.http = RestClient.builder().baseUrl(gemini.baseUrl()).requestFactory(rf).build();
    }

    @Override
    public boolean isConfigured() {
        return gemini != null && gemini.apiKey() != null && !gemini.apiKey().isBlank();
    }

    @Override
    public ChatReply reply(String model, String system, List<ChatTurn> turns, boolean webSearch) {
        if (!isConfigured()) throw new AiException(AiException.Kind.NOT_CONFIGURED, "Gemini chưa có khoá API");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("systemInstruction", Map.of("parts", List.of(Map.of("text", system))));
        List<Map<String, Object>> contents = new ArrayList<>();
        for (ChatTurn t : turns) {
            contents.add(Map.of("role", t.role(), "parts", List.of(Map.of("text", t.text()))));
        }
        body.put("contents", contents);
        body.put("generationConfig", Map.of("maxOutputTokens", maxOutputTokens, "temperature", 0.4));
        if (webSearch) body.put("tools", List.of(Map.of("google_search", Map.of())));

        JsonNode res = post("/models/" + model + ":generateContent", body);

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
        if ("MAX_TOKENS".equals(finish)) text.append("\n\n_(Câu trả lời dài nên đã bị cắt bớt — hãy hỏi tiếp phần còn lại.)_");
        JsonNode usage = res.path("usageMetadata");
        int out = usage.path("candidatesTokenCount").asInt(0) + usage.path("thoughtsTokenCount").asInt(0);
        return new ChatReply(text.toString().trim(), usage.path("promptTokenCount").asInt(0), out, sources(cand));
    }

    /** Nguồn web từ groundingMetadata (chỉ có khi bật Google Search), bỏ trùng, tối đa 8. */
    static List<ChatReply.Source> sources(JsonNode cand) {
        Set<String> seen = new LinkedHashSet<>();
        List<ChatReply.Source> out = new ArrayList<>();
        for (JsonNode chunk : cand.path("groundingMetadata").path("groundingChunks")) {
            JsonNode web = chunk.path("web");
            String url = web.path("uri").asText("");
            if (url.isBlank() || !seen.add(url) || out.size() >= 8) continue;
            String title = web.path("title").asText("");
            out.add(new ChatReply.Source(title.isBlank() ? url : title, url));
        }
        return out;
    }

    private JsonNode post(String uri, Object body) {
        try {
            return http.post().uri(uri)
                .header("x-goog-api-key", gemini.apiKey())
                .body(body)
                .retrieve()
                .body(JsonNode.class);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            String detail = shorten(e.getResponseBodyAsString());
            if (status == 429 && detail.toLowerCase().contains("exceeded your current quota")) {
                throw new AiException(AiException.Kind.OUT_OF_QUOTA, "gemini hết hạn mức: " + detail, 0, e);
            }
            if (status == 429 || status >= 500) {
                throw new AiException(AiException.Kind.RETRYABLE, "gemini HTTP " + status + ": " + detail, 0, e);
            }
            throw new AiException(AiException.Kind.REJECTED, "gemini HTTP " + status + ": " + detail, 0, e);
        } catch (ResourceAccessException e) {
            throw new AiException(AiException.Kind.RETRYABLE, "gemini không kết nối được hoặc quá thời gian chờ", 0, e);
        }
    }

    private static String shorten(String s) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > 300 ? t.substring(0, 300) + "…" : t;
    }
}
