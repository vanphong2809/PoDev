package com.interviewvault.articlechat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.interviewvault.tutor.AiException;
import com.interviewvault.tutor.TutorProperties;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Định dạng request hội thoại gửi Gemini và cách đọc phản hồi, bằng máy chủ HTTP giả. */
class GeminiChatClientTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;
    private int status = 200;
    private String body = "{}";
    private final List<JsonNode> requests = new ArrayList<>();
    private final List<String> paths = new ArrayList<>();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            paths.add(ex.getRequestURI().getPath());
            requests.add(mapper.readTree(ex.getRequestBody().readAllBytes()));
            byte[] out = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private GeminiChatClient client() {
        TutorProperties.Provider p = new TutorProperties.Provider("k", "gemini-x", "http://127.0.0.1:" + server.getAddress().getPort(),
            null, Duration.ofSeconds(5), 0, null, null);
        return new GeminiChatClient(p, Duration.ofSeconds(5), 2048);
    }

    @Test
    void sendsSystemHistoryAndSearchTool() {
        body = """
            {"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"nghĩ","thought":true},{"text":"Trả lời"}]},
              "groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://a","title":"A"}},{"web":{"uri":"https://a","title":"A"}}]}}],
             "usageMetadata":{"promptTokenCount":100,"candidatesTokenCount":5,"thoughtsTokenCount":3}}""";
        ChatReply r = client().reply("gemini-4-hydrogen", "SYS",
            List.of(new ChatTurn("user", "hỏi 1"), new ChatTurn("model", "đáp 1"), new ChatTurn("user", "hỏi 2")), true);

        assertThat(r.text()).isEqualTo("Trả lời");
        assertThat(r.inputTokens()).isEqualTo(100);
        assertThat(r.outputTokens()).isEqualTo(8);
        assertThat(r.sources()).containsExactly(new ChatReply.Source("A", "https://a"));
        assertThat(paths.get(0)).isEqualTo("/models/gemini-4-hydrogen:generateContent");
        JsonNode req = requests.get(0);
        assertThat(req.at("/systemInstruction/parts/0/text").asText()).isEqualTo("SYS");
        assertThat(req.path("contents")).hasSize(3);
        assertThat(req.at("/contents/1/role").asText()).isEqualTo("model");
        assertThat(req.at("/tools/0").has("google_search")).isTrue();
    }

    @Test
    void noToolsWithoutSearch() {
        body = "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"ok\"}]}}]}";
        client().reply("m", "SYS", List.of(new ChatTurn("user", "hỏi")), false);
        assertThat(requests.get(0).has("tools")).isFalse();
    }

    @Test
    void mapsErrors() {
        status = 503;
        body = "{\"error\":{\"message\":\"high demand\"}}";
        assertThatThrownBy(() -> client().reply("m", "S", List.of(new ChatTurn("user", "q")), false))
            .isInstanceOfSatisfying(AiException.class, e -> assertThat(e.kind()).isEqualTo(AiException.Kind.RETRYABLE));
        status = 429;
        body = "{\"error\":{\"message\":\"You exceeded your current quota\"}}";
        assertThatThrownBy(() -> client().reply("m", "S", List.of(new ChatTurn("user", "q")), true))
            .isInstanceOfSatisfying(AiException.class, e -> assertThat(e.kind()).isEqualTo(AiException.Kind.OUT_OF_QUOTA));
    }
}
