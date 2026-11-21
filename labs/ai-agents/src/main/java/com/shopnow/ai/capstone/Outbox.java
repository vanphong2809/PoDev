package com.shopnow.ai.capstone;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Capstone – Outbox: agent không gửi gì ra ngoài; nó xếp thông điệp vào đây với khoá idempotent.
 * Ghi trùng khoá bị bỏ qua, nên chạy lại task hay chạy tiếp run không bao giờ tạo thông điệp thứ hai.
 * Một tiến trình khác (ngoài lab) đọc outbox, cho người xem nếu cần, rồi gửi qua kênh thật.
 */
public final class Outbox {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path file;

    public Outbox(Path file) {
        this.file = file;
    }

    public synchronized boolean enqueue(String idempotencyKey, String ticketId, String body) {
        if (keys().contains(idempotencyKey)) {
            return false;
        }
        try {
            Files.createDirectories(file.getParent());
            String line = JSON.writeValueAsString(Map.of("key", idempotencyKey, "ticketId", ticketId, "body", body));
            Files.writeString(file, line + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            return true;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public synchronized Set<String> keys() {
        Set<String> keys = new HashSet<>();
        if (!Files.exists(file)) {
            return keys;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) {
                    JsonNode n = JSON.readTree(line);
                    keys.add(n.get("key").asText());
                }
            }
            return keys;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
