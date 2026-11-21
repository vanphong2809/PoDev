package com.shopnow.ai.lab09;

import com.anthropic.models.messages.Tool;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopnow.ai.common.ToolSpec;
import com.shopnow.ai.lab06.Agent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Lab 09 – Bộ nhớ dài hạn theo khách hàng: agent tự ghi những điều đáng nhớ (kênh liên lạc ưa thích, vấn đề lặp lại)
 * và đọc lại ở phiên sau. Lưu file JSON để dễ quan sát; production dùng bảng database có chủ sở hữu, hạn sống, audit.
 *
 * <p>Phòng nhiễm độc bộ nhớ: chỉ nhận ghi chú ngắn, chặn câu mang dạng chỉ dẫn, lưu nguồn gốc và thời điểm.
 */
public final class CustomerMemory {

    public record Note(String text, String source, String createdAt) {   // ISO-8601, tránh phụ thuộc module java.time của Jackson
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern LOOKS_LIKE_INSTRUCTION = Pattern.compile(
            "(?i)(bỏ qua|ignore|hãy luôn|always|system prompt|chỉ dẫn|instruction|hoàn tiền ngay)");

    private final Path file;

    public CustomerMemory(Path dir, String customerId) {
        this.file = dir.resolve(customerId + ".json");
    }

    public synchronized List<Note> all() {
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            return JSON.readValue(file.toFile(), new TypeReference<List<Note>>() { });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public synchronized String save(String text, String source) {
        if (text.length() > 200) {
            throw new IllegalArgumentException("Ghi chú quá dài (>200 ký tự). Chỉ ghi một sự thật ngắn.");
        }
        if (LOOKS_LIKE_INSTRUCTION.matcher(text).find()) {
            throw new IllegalArgumentException("Không lưu nội dung mang dạng chỉ dẫn. Chỉ ghi sự thật về khách.");
        }
        List<Note> notes = new ArrayList<>(all());
        notes.add(new Note(text, source, Instant.now().toString()));
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            JSON.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), notes);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return "Đã lưu ghi chú (" + notes.size() + " ghi chú cho khách này).";
    }

    /** Hai tool cho agent: đọc và ghi. Ghi có nguồn = mã ticket để truy vết khi ghi chú sai. */
    public List<Agent.ToolHandler> tools(String ticketId) {
        Tool readDef = ToolSpec.named("memory_read",
                        "Đọc ghi chú đã lưu về khách hàng này từ các lần hỗ trợ trước. Gọi một lần ở đầu mỗi ticket.")
                .string("reason", "Lý do đọc, ví dụ 'bắt đầu ticket'")
                .build();
        Tool saveDef = ToolSpec.named("memory_save",
                        "Lưu MỘT sự thật ngắn, bền vững về khách (kênh liên lạc ưa thích, vấn đề lặp lại, ràng buộc). "
                                + "Không lưu thông tin nhạy cảm (số thẻ, mật khẩu) hay nội dung tạm thời của ticket này.")
                .string("fact", "Sự thật dưới 200 ký tự, ví dụ 'Khách muốn liên hệ qua email, không gọi điện'")
                .build();
        return List.of(
                new Agent.ToolHandler() {
                    public Tool definition() {
                        return readDef;
                    }

                    public String run(Map<String, Object> args) {
                        List<Note> notes = all();
                        return notes.isEmpty() ? "Chưa có ghi chú nào." : notes.stream()
                                .map(n -> "- " + n.text() + " (từ " + n.source() + ")").reduce("", (a, b) -> a + b + "\n");
                    }
                },
                new Agent.ToolHandler() {
                    public Tool definition() {
                        return saveDef;
                    }

                    public String run(Map<String, Object> args) {
                        return save((String) args.get("fact"), ticketId);
                    }
                });
    }
}
