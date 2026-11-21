package com.shopnow.ai.lab11;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.shopnow.ai.common.Llm;
import com.shopnow.ai.common.ShopNowData;
import com.shopnow.ai.lab06.Agent;
import com.shopnow.ai.lab10.Specialists;
import com.shopnow.ai.lab10.Specialists.TaskContract;
import com.shopnow.ai.lab11.Plan.PlanTask;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * Lab 11 – Thực thi kế hoạch theo thứ tự topo: task nào đủ phụ thuộc thì chạy (song song), kiểm chứng kết quả theo
 * tiêu chí, thử lại một lần kèm góp ý, hỏi duyệt cho task có tác dụng phụ, bỏ qua task phụ thuộc vào task hỏng.
 * Trạng thái là dữ liệu thuần (TaskState) để lab12 lưu xuống đĩa và chạy tiếp sau sự cố.
 */
public final class PlanExecutor {

    public enum Status { PENDING, WAITING_APPROVAL, DONE, FAILED, REJECTED, SKIPPED }

    public enum Decision { APPROVED, REJECTED, PENDING }

    public enum RunStatus { COMPLETED, PAUSED, FAILED }

    /** Trường public để Jackson lưu/đọc trực tiếp (lab12). */
    public static final class TaskState {
        public Status status = Status.PENDING;
        public String output = "";
        public int attempts;
        public String note = "";
    }

    public interface Hooks {
        Decision approval(PlanTask task);

        void checkpoint(Map<String, TaskState> states);

        default void onEvent(String event) {
            System.out.println("  " + event);
        }
    }

    public record Verdict(boolean pass, @JsonPropertyDescription("Lý do ngắn, chỉ ra tiêu chí chưa đạt") String reason) {
    }

    static final int MAX_ATTEMPTS = 2;

    private final String inputs;
    private final UnaryOperator<Agent> customize;

    public PlanExecutor(String inputs) {
        this(inputs, a -> a);
    }

    /** customize: gắn tracing, gateway... vào mọi agent worker mà không sửa Specialists (capstone dùng). */
    public PlanExecutor(String inputs, UnaryOperator<Agent> customize) {
        this.inputs = inputs;
        this.customize = customize;
    }

    public RunStatus execute(Plan plan, Map<String, TaskState> states, Hooks hooks) {
        plan.tasks().forEach(t -> states.putIfAbsent(t.id(), new TaskState()));
        while (true) {
            skipDependentsOfBroken(plan, states, hooks);
            List<PlanTask> runnable = new ArrayList<>();
            for (PlanTask t : plan.tasks()) {
                TaskState s = states.get(t.id());
                boolean ready = (s.status == Status.PENDING || s.status == Status.WAITING_APPROVAL)
                        && t.dependsOn().stream().allMatch(d -> states.get(d).status == Status.DONE);
                if (!ready) {
                    continue;
                }
                if (t.requiresApproval()) {
                    Decision d = hooks.approval(t);
                    if (d == Decision.PENDING) {
                        s.status = Status.WAITING_APPROVAL;
                        continue;
                    }
                    if (d == Decision.REJECTED) {
                        s.status = Status.REJECTED;
                        s.note = "Người duyệt từ chối";
                        hooks.onEvent(t.id() + " bị từ chối");
                        continue;
                    }
                }
                runnable.add(t);
            }

            if (runnable.isEmpty()) {
                hooks.checkpoint(states);
                if (states.values().stream().anyMatch(s -> s.status == Status.WAITING_APPROVAL)) {
                    return RunStatus.PAUSED;                   // chờ người: lưu lại và thoát, không giữ thread
                }
                boolean allDone = states.values().stream().allMatch(s -> s.status == Status.DONE);
                return allDone ? RunStatus.COMPLETED : RunStatus.FAILED;
            }

            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> futures = runnable.stream()
                        .map(t -> pool.submit(() -> runOne(plan, t, states, hooks)))
                        .collect(Collectors.toList());
                for (Future<?> f : futures) {
                    try {
                        f.get();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
            hooks.checkpoint(states);                          // điểm lưu sau mỗi đợt
        }
    }

    private void runOne(Plan plan, PlanTask t, Map<String, TaskState> states, Hooks hooks) {
        TaskState s = states.get(t.id());
        s.attempts++;
        hooks.onEvent("▶ " + t.id() + " " + t.role() + ": " + t.title() + " (lần " + s.attempts + ")");
        String depOutputs = t.dependsOn().stream()
                .map(d -> "<result task=\"" + d + "\" title=\"" + plan.task(d).title() + "\">\n" + states.get(d).output + "\n</result>")
                .collect(Collectors.joining("\n"));
        String feedback = s.note.isBlank() ? "" : "\nLần trước chưa đạt vì: " + s.note;
        TaskContract contract = new TaskContract(t.role(), t.title() + ". " + t.instructions() + feedback,
                "<inputs>\n" + inputs + "\n</inputs>\n" + depOutputs,
                "Kết quả đáp ứng tiêu chí: " + t.acceptanceCriteria(),
                "Chỉ làm task này; không liên hệ khách; không làm việc của task khác.");

        // Task đã được duyệt ở cấp kế hoạch: worker chỉ được tạo hoàn tiền cho đơn có trong chỉ dẫn của task
        Agent.Approver scoped = (tool, args) -> args.get("order_id") instanceof String orderId
                && !orderId.isBlank()
                && t.instructions().contains(ShopNowData.normalize(orderId));
        Agent.Result r;
        try {
            r = customize.apply(Specialists.create(t.role(), scoped)).run(contract.render());
        } catch (RuntimeException e) {
            // lỗi hạ tầng (hết ngân sách, công tắc tắt, API lỗi sau retry): task thất bại, run không sập
            fail(t, s, "lỗi khi chạy worker: " + e.getMessage(), hooks);
            return;
        }

        if (r.outcome() != Agent.Outcome.DONE) {
            fail(t, s, "worker dừng với " + r.outcome(), hooks);
            return;
        }
        Verdict v = Llm.structured(Verdict.class, Llm.FAST_MODEL,
                "Kiểm tra kết quả có đạt tiêu chí không. Khắt khe, chỉ dựa vào nội dung kết quả.",
                "<criteria>" + t.acceptanceCriteria() + "</criteria>\n<result>" + r.answer() + "</result>");
        if (v.pass()) {
            s.status = Status.DONE;
            s.output = r.answer();
            s.note = "";
            hooks.onEvent("✔ " + t.id() + " đạt (" + String.format("$%.4f", r.usd()) + ")");
        } else {
            fail(t, s, v.reason(), hooks);
        }
    }

    private static void fail(PlanTask t, TaskState s, String reason, Hooks hooks) {
        s.note = reason;
        if (s.attempts < MAX_ATTEMPTS) {
            s.status = Status.PENDING;                         // thử lại ở đợt sau, kèm góp ý
            hooks.onEvent("↻ " + t.id() + " chưa đạt: " + reason);
        } else {
            s.status = Status.FAILED;
            hooks.onEvent("✘ " + t.id() + " thất bại: " + reason);
        }
    }

    private static void skipDependentsOfBroken(Plan plan, Map<String, TaskState> states, Hooks hooks) {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (PlanTask t : plan.tasks()) {
                TaskState s = states.get(t.id());
                if (s.status != Status.PENDING) {
                    continue;
                }
                boolean broken = t.dependsOn().stream().map(states::get).anyMatch(d ->
                        d.status == Status.FAILED || d.status == Status.REJECTED || d.status == Status.SKIPPED);
                if (broken) {
                    s.status = Status.SKIPPED;
                    s.note = "phụ thuộc task không hoàn thành";
                    hooks.onEvent("⤼ " + t.id() + " bỏ qua");
                    changed = true;
                }
            }
        }
    }
}
