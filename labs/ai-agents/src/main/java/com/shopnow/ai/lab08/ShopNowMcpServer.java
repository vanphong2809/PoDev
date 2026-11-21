package com.shopnow.ai.lab08;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shopnow.ai.lab04.OrderTools;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Lab 08 – MCP server tối giản tự viết (stdio, JSON-RPC 2.0) đưa tool tra đơn hàng ShopNow cho mọi MCP host
 * (Claude Code, Claude Desktop, IDE...). Viết tay để thấy giao thức; production nên dùng SDK MCP chính thức.
 *
 * <p>Hỗ trợ cả hai "thời kỳ" của giao thức:
 * <ul>
 *   <li>Legacy (2025-11-25 trở về trước): host mở bằng {@code initialize}.</li>
 *   <li>Modern (2026-07-28): không handshake; mỗi request mang phiên bản trong {@code _meta};
 *       server phải có {@code server/discover}.</li>
 * </ul>
 * QUY TẮC stdio: stdout chỉ dành cho message JSON-RPC (mỗi dòng một message); log ghi ra stderr.
 *
 * <p>Build: mvn -q package dependency:copy-dependencies
 * <br>Chạy: java -cp "target/classes:target/dependency/*" com.shopnow.ai.lab08.ShopNowMcpServer
 */
public class ShopNowMcpServer {

    static final List<String> SUPPORTED = List.of("2026-07-28", "2025-11-25");
    static final String VERSION_KEY = "io.modelcontextprotocol/protocolVersion";
    static final ObjectMapper JSON = new ObjectMapper();
    static final PrintStream OUT = new PrintStream(System.out, true, StandardCharsets.UTF_8);

    public static void main(String[] args) throws Exception {
        System.setOut(System.err);                       // chặn mọi println vô tình làm hỏng kênh stdout
        var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode request = JSON.readTree(line);
            ObjectNode response = handle(request);
            if (response != null) {                      // notification (không có id) thì không trả lời
                OUT.println(JSON.writeValueAsString(response));
            }
        }
    }

    static ObjectNode handle(JsonNode req) {
        String method = req.path("method").asText();
        JsonNode id = req.get("id");
        System.err.println("[mcp] " + method);
        if (id == null) {
            return null;                                 // ví dụ notifications/initialized
        }
        // Modern: kiểm tra phiên bản khai báo trong _meta của từng request
        String version = req.path("params").path("_meta").path(VERSION_KEY).asText(null);
        if (version != null && !SUPPORTED.contains(version)) {
            ObjectNode data = JSON.createObjectNode();
            data.set("supported", JSON.valueToTree(SUPPORTED));
            data.put("requested", version);
            return error(id, -32022, "Unsupported protocol version", data);
        }
        try {
            return switch (method) {
                case "initialize" -> result(id, initialize());              // legacy handshake
                case "server/discover" -> result(id, discover());           // modern
                case "ping" -> result(id, JSON.createObjectNode());         // legacy
                case "tools/list" -> result(id, toolsList());
                case "tools/call" -> result(id, toolsCall(req.path("params")));
                default -> error(id, -32601, "Method not found: " + method, null);
            };
        } catch (UnknownToolException e) {
            return error(id, -32602, e.getMessage(), null);                 // lỗi giao thức
        }
    }

    static ObjectNode initialize() {
        ObjectNode r = JSON.createObjectNode();
        r.put("protocolVersion", "2025-11-25");
        r.set("capabilities", JSON.valueToTree(Map.of("tools", Map.of("listChanged", false))));
        r.set("serverInfo", JSON.valueToTree(Map.of("name", "shopnow-orders", "version", "1.0.0")));
        r.put("instructions", INSTRUCTIONS);
        return r;
    }

    static ObjectNode discover() {
        ObjectNode r = JSON.createObjectNode();
        r.put("resultType", "complete");
        r.set("supportedVersions", JSON.valueToTree(SUPPORTED));
        r.set("capabilities", JSON.valueToTree(Map.of("tools", Map.of())));
        r.set("_meta", JSON.valueToTree(Map.of("io.modelcontextprotocol/serverInfo",
                Map.of("name", "shopnow-orders", "version", "1.0.0"))));
        r.put("instructions", INSTRUCTIONS);
        r.put("ttlMs", 3_600_000);
        r.put("cacheScope", "public");
        return r;
    }

    static final String INSTRUCTIONS =
            "Tra cứu đơn hàng, vận chuyển và chính sách của ShopNow. Chỉ đọc, không thay đổi dữ liệu.";

    /** Thứ tự tool cố định giữa các lần gọi: host cache được, prompt cache của model trúng được. */
    static ObjectNode toolsList() {
        ArrayNode tools = JSON.createArrayNode();
        tools.add(tool("get_order", "Tra đơn hàng", "Tra thông tin một đơn hàng ShopNow theo mã đơn.",
                "order_id", "Mã đơn, ví dụ A1029"));
        tools.add(tool("get_shipment", "Tra vận chuyển", "Tra hành trình vận chuyển của một đơn hàng ShopNow.",
                "order_id", "Mã đơn, ví dụ A1029"));
        tools.add(tool("search_policy", "Tìm chính sách",
                "Tìm trong chính sách đổi trả, giao hàng, hoàn tiền, bảo hành của ShopNow.",
                "query", "Từ khoá tiếng Việt ngắn"));
        ObjectNode r = JSON.createObjectNode();
        r.put("resultType", "complete");
        r.set("tools", tools);
        r.put("ttlMs", 300_000);
        r.put("cacheScope", "public");
        return r;
    }

    static ObjectNode tool(String name, String title, String description, String param, String paramDesc) {
        ObjectNode t = JSON.createObjectNode();
        t.put("name", name);
        t.put("title", title);
        t.put("description", description);
        // ObjectNode giữ thứ tự chèn: schema giống hệt nhau giữa các lần khởi động (Map.of thì không)
        ObjectNode schema = t.putObject("inputSchema");
        schema.put("type", "object");
        schema.putObject("properties").putObject(param).put("type", "string").put("description", paramDesc);
        schema.putArray("required").add(param);
        schema.put("additionalProperties", false);
        t.putObject("annotations").put("readOnlyHint", true).put("openWorldHint", false);
        return t;
    }

    static ObjectNode toolsCall(JsonNode params) {
        String name = params.path("name").asText();
        if (!List.of("get_order", "get_shipment", "search_policy").contains(name)) {
            throw new UnknownToolException("Unknown tool: " + name);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> arguments = JSON.convertValue(params.path("arguments"), Map.class);
        ObjectNode r = JSON.createObjectNode();
        r.put("resultType", "complete");
        String text;
        boolean isError = false;
        try {
            text = OrderTools.call(name, arguments == null ? Map.of() : arguments);
        } catch (IllegalArgumentException e) {
            text = e.getMessage();                                         // lỗi thực thi: model đọc và tự sửa
            isError = true;
        }
        r.set("content", JSON.valueToTree(List.of(Map.of("type", "text", "text", text))));
        r.put("isError", isError);
        return r;
    }

    static ObjectNode result(JsonNode id, ObjectNode result) {
        ObjectNode r = JSON.createObjectNode();
        r.put("jsonrpc", "2.0");
        r.set("id", id);
        r.set("result", result);
        return r;
    }

    static ObjectNode error(JsonNode id, int code, String message, JsonNode data) {
        ObjectNode e = JSON.createObjectNode();
        e.put("code", code);
        e.put("message", message);
        if (data != null) {
            e.set("data", data);
        }
        ObjectNode r = JSON.createObjectNode();
        r.put("jsonrpc", "2.0");
        r.set("id", id);
        r.set("error", e);
        return r;
    }

    static final class UnknownToolException extends RuntimeException {
        UnknownToolException(String message) {
            super(message);
        }
    }
}
