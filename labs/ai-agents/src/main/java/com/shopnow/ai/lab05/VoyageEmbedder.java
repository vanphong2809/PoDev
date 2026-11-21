package com.shopnow.ai.lab05;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lab 05 – Gọi API embedding của Voyage AI (nhà cung cấp embedding được Anthropic khuyến nghị;
 * Claude API không có endpoint embedding). Cần biến môi trường VOYAGE_API_KEY.
 *
 * <p>input_type quan trọng: "document" khi nạp tài liệu, "query" khi nhúng câu hỏi.
 * Model và số chiều phải GIỐNG NHAU giữa lúc nạp và lúc truy vấn.
 */
public final class VoyageEmbedder {

    public enum InputType { document, query }

    private static final URI ENDPOINT = URI.create("https://api.voyageai.com/v1/embeddings");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final String apiKey;
    private final String model;

    public VoyageEmbedder(String model) {
        this.apiKey = System.getenv("VOYAGE_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("Thiếu VOYAGE_API_KEY");
        }
        this.model = model;
    }

    /** Nhúng một lô văn bản; trả về vector theo đúng thứ tự đầu vào. */
    public List<float[]> embed(List<String> texts, InputType type) {
        try {
            String body = json.writeValueAsString(Map.of(
                    "input", texts,
                    "model", model,
                    "input_type", type.name()));
            HttpRequest request = HttpRequest.newBuilder(ENDPOINT)
                    .timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Voyage trả " + response.statusCode() + ": " + response.body());
            }
            JsonNode data = json.readTree(response.body()).get("data");
            List<float[]> vectors = new ArrayList<>(texts.size());
            for (int i = 0; i < texts.size(); i++) {
                vectors.add(null);
            }
            for (JsonNode item : data) {                       // kết quả có trường index: không giả định thứ tự
                JsonNode emb = item.get("embedding");
                float[] v = new float[emb.size()];
                for (int i = 0; i < v.length; i++) {
                    v[i] = (float) emb.get(i).asDouble();
                }
                vectors.set(item.get("index").asInt(), v);
            }
            return vectors;
        } catch (IOException e) {
            throw new IllegalStateException("Lỗi gọi Voyage", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
