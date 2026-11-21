package com.shopnow.ai.common;

import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.Tool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dựng định nghĩa tool (tên, mô tả, JSON Schema) gọn hơn builder gốc của SDK.
 * Mọi tool ở đây bật strict: tham số model gửi luôn khớp schema (không thừa trường, đúng kiểu).
 */
public final class ToolSpec {

    private final String name;
    private final String description;
    private final Map<String, Map<String, Object>> properties = new LinkedHashMap<>();

    private ToolSpec(String name, String description) {
        this.name = name;
        this.description = description;
    }

    public static ToolSpec named(String name, String description) {
        return new ToolSpec(name, description);
    }

    public ToolSpec string(String param, String description) {
        properties.put(param, Map.of("type", "string", "description", description));
        return this;
    }

    public ToolSpec integer(String param, String description) {
        properties.put(param, Map.of("type", "integer", "description", description));
        return this;
    }

    public ToolSpec enumeration(String param, String description, List<String> values) {
        properties.put(param, Map.of("type", "string", "description", description, "enum", values));
        return this;
    }

    /** Mọi tham số đều bắt buộc: tool đơn giản, dễ đoán, hợp với strict. */
    public Tool build() {
        Tool.InputSchema.Properties.Builder props = Tool.InputSchema.Properties.builder();
        properties.forEach((k, v) -> props.putAdditionalProperty(k, JsonValue.from(v)));
        return Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(Tool.InputSchema.builder()
                        .properties(props.build())
                        .required(List.copyOf(properties.keySet()))
                        .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                        .build())
                .strict(true)
                .build();
    }
}
