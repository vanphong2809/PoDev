package com.interviewvault.tutor;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Gemini chính quá giờ/quá tải → chuyển ngay sang model Gemini dự phòng (máy chủ HTTP giả, không gọi thật). */
class GeminiFallbackTest {

    private static final String QUESTION = "{\\\"question\\\":\\\"Q?\\\",\\\"keyPoints\\\":[\\\"a\\\",\\\"b\\\",\\\"c\\\"],\\\"bonusPoints\\\":[],"
        + "\\\"pitfalls\\\":[],\\\"modelAnswer\\\":\\\"M\\\",\\\"hint1\\\":\\\"h1\\\",\\\"hint2\\\":\\\"h2\\\"}";
    private static final String OK = "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"" + QUESTION
        + "\"}]}}],\"usageMetadata\":{\"promptTokenCount\":10,\"candidatesTokenCount\":5}}";

    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;
    /** Hành vi theo model: "slow" (ngủ quá timeout), "503", còn lại trả OK. */
    private final Map<String, String> behaviour = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> hits = new ConcurrentHashMap<>();
    private final List<JsonNode> bodies = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.createContext("/", ex -> {
            String path = ex.getRequestURI().getPath();
            String model = path.substring(path.lastIndexOf('/') + 1, path.indexOf(':'));
            hits.computeIfAbsent(model, k -> new AtomicInteger()).incrementAndGet();
            bodies.add(mapper.readTree(ex.getRequestBody().readAllBytes()));
            String mode = behaviour.getOrDefault(model, "ok");
            if (mode.equals("slow")) {
                try { Thread.sleep(3000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            }
            int status = mode.equals("503") ? 503 : 200;
            byte[] out = (status == 200 ? OK : "{\"error\":{\"message\":\"high demand\"}}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            try {
                ex.sendResponseHeaders(status, out.length);
                ex.getResponseBody().write(out);
            } catch (IOException ignored) {
                // client đã ngắt vì quá thời gian chờ
            }
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private TutorProperties props(String model, String fallback, Integer budget) {
        var gemini = new TutorProperties.Provider("test-key", model, "http://127.0.0.1:" + server.getAddress().getPort(),
            null, Duration.ofSeconds(1), 4000, budget, fallback);
        return new TutorProperties(List.of("gemini"), null, gemini, 100, 70, 3, Duration.ofMinutes(5), false);
    }

    private static final QuestionRequest REQ = new QuestionRequest(new QuestionPick("redis", "basic", "concept"), "Redis",
        List.of("Cấu trúc dữ liệu"), List.of(), List.of());

    private int hits(String model) {
        return hits.getOrDefault(model, new AtomicInteger()).get();
    }

    @Test
    void primaryTimeoutSwitchesToFallbackWithoutRetrying() {
        behaviour.put("main", "slow");
        TutorAi ai = TutorAiConfig.build(props("main", "lite", 512), mapper, Clock.systemUTC());

        AiResult<GeneratedQuestion> r = ai.generateQuestion(REQ);

        assertThat(r.value().question()).isEqualTo("Q?");
        assertThat(r.call().model()).isEqualTo("lite");
        assertThat(r.call().usedFallback()).isTrue();
        assertThat(hits("main")).isEqualTo(1);
        assertThat(hits("lite")).isEqualTo(1);
    }

    @Test
    void primaryOverloadedSwitchesToFallback() {
        behaviour.put("main", "503");
        TutorAi ai = TutorAiConfig.build(props("main", "lite", 512), mapper, Clock.systemUTC());

        assertThat(ai.generateQuestion(REQ).call().model()).isEqualTo("lite");
        assertThat(hits("main")).isEqualTo(1);
    }

    @Test
    void healthyPrimaryIsUsedWithThinkingBudgetAndFallbackHasNone() {
        TutorAi ai = TutorAiConfig.build(props("main", "lite", 512), mapper, Clock.systemUTC());
        assertThat(ai.generateQuestion(REQ).call().model()).isEqualTo("main");
        assertThat(hits("lite")).isZero();
        assertThat(bodies.get(0).path("generationConfig").path("thinkingConfig").path("thinkingBudget").asInt()).isEqualTo(512);

        behaviour.put("main", "503");
        bodies.clear();
        ai.generateQuestion(REQ);
        JsonNode liteBody = bodies.get(bodies.size() - 1);
        assertThat(liteBody.path("generationConfig").has("thinkingConfig")).isFalse();
    }

    @Test
    void withoutFallbackPrimaryStillRetries() {
        behaviour.put("main", "503");
        TutorAi ai = TutorAiConfig.build(props("main", "", null), mapper, Clock.systemUTC());
        assertThat(ai).isInstanceOf(GeminiTutorAi.class);
        try {
            ai.generateQuestion(REQ);
        } catch (AiException expected) {
            assertThat(expected.kind()).isEqualTo(AiException.Kind.RETRYABLE);
        }
        assertThat(hits("main")).isEqualTo(3);
    }
}
