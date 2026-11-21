package com.shopnow.ai.lab12;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopnow.ai.lab11.Plan;
import com.shopnow.ai.lab11.PlanExecutor.TaskState;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lab 12 – Lưu trạng thái một lần chạy xuống đĩa sau MỖI thay đổi quan trọng (checkpoint): kế hoạch, trạng thái task,
 * quyết định duyệt, nhật ký sự kiện. Ghi ra file tạm rồi đổi tên (atomic) để không bao giờ để lại file hỏng nửa chừng.
 * Production: bảng PostgreSQL (run, task_state, approval, event) trong transaction, thay cho file JSON.
 */
public final class RunStore {

    /** Trường public để Jackson đọc/ghi trực tiếp. */
    public static final class RunState {
        public String runId;
        public String goal;
        public String inputs;
        public Plan plan;
        public Map<String, TaskState> states = new LinkedHashMap<>();
        /** taskId → "yes" | "no" (người duyệt ghi vào lúc nào cũng được, kể cả khi không có tiến trình nào chạy). */
        public Map<String, String> decisions = new LinkedHashMap<>();
        public String status = "CREATED";
        /** Capstone: 1 = phân tích (kế hoạch mẫu), 2 = hành động (task do code sinh). */
        public int phase = 1;
        /** Capstone: ticket chuyển nhân viên, kèm lý do. */
        public List<String> escalations = new ArrayList<>();
        /** Chi phí đã dùng, lưu bền để ngân sách đúng cả khi chạy tiếp ở tiến trình khác. */
        public double spentUsd;
        /** Capstone: dữ liệu đầu vào có cấu trúc (JSON) để code kiểm tra kết luận của agent khi chạy tiếp. */
        public String inputJson;
        public List<String> events = new ArrayList<>();
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path dir;

    public RunStore(Path dir) {
        this.dir = dir;
    }

    public synchronized void save(RunState run) {
        try {
            Files.createDirectories(dir);
            Path target = dir.resolve(run.runId + ".json");
            Path tmp = dir.resolve(run.runId + ".json.tmp");
            JSON.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), run);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public boolean exists(String runId) {
        return Files.exists(dir.resolve(runId + ".json"));
    }

    public RunState load(String runId) {
        try {
            return JSON.readValue(dir.resolve(runId + ".json").toFile(), RunState.class);
        } catch (IOException e) {
            throw new UncheckedIOException("Không đọc được run " + runId, e);
        }
    }

    public synchronized void event(RunState run, String text) {
        run.events.add(Instant.now() + " " + text);
        save(run);
    }
}
