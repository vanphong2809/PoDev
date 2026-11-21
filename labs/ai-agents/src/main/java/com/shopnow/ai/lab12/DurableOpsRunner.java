package com.shopnow.ai.lab12;

import com.shopnow.ai.lab11.Plan;
import com.shopnow.ai.lab11.Plan.PlanTask;
import com.shopnow.ai.lab11.PlanExecutor;
import com.shopnow.ai.lab11.PlanExecutor.Decision;
import com.shopnow.ai.lab11.PlanExecutor.RunStatus;
import com.shopnow.ai.lab11.PlanExecutor.Status;
import com.shopnow.ai.lab11.PlanExecutor.TaskState;
import com.shopnow.ai.lab11.Planner;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Lab 12 – Chạy kế hoạch một cách bền vững (durable): mọi trạng thái nằm trong RunStore, tiến trình có thể chết bất cứ
 * lúc nào và chạy tiếp từ checkpoint cuối; duyệt là bất đồng bộ (người duyệt ghi quyết định, lần chạy sau đọc vào).
 *
 * <p>Lệnh (tham số -Dexec.args="..."):
 * <pre>
 *   start                         lập kế hoạch tuần, lưu, chạy tới khi xong hoặc phải chờ duyệt
 *   status  &lt;runId&gt;              xem trạng thái
 *   approve &lt;runId&gt; &lt;taskId&gt; yes|no   ghi quyết định duyệt
 *   resume  &lt;runId&gt;              chạy tiếp (sau sự cố hoặc sau khi duyệt)
 * </pre>
 * Mô phỏng sự cố: đặt biến môi trường CRASH_AFTER=t2 → tiến trình tự chết ngay sau khi t2 xong và đã checkpoint.
 */
public class DurableOpsRunner {

    static final RunStore STORE = new RunStore(Path.of("target", "runs"));

    static final String INPUTS = """
            Ticket tồn đọng:
            - T-2001 (Nguyễn Thị Lan): đơn A1029 hẹn 11/11 chưa tới, muốn huỷ và hoàn tiền.
            - T-2002 (Trần Văn Minh): đơn A5512 báo đã giao nhưng chưa nhận.
            - T-2003 (Lê Hoàng Yến): tai nghe đơn B2210 bên trái mất tiếng, muốn đổi.""";

    public static void main(String[] args) {
        String cmd = args.length > 0 ? args[0] : "start";
        switch (cmd) {
            case "start" -> start();
            case "status" -> status(STORE.load(args[1]));
            case "approve" -> approve(args[1], args[2], args[3]);
            case "resume" -> resume(STORE.load(args[1]));
            default -> System.out.println("Lệnh: start | status <runId> | approve <runId> <taskId> yes|no | resume <runId>");
        }
    }

    static void start() {
        RunStore.RunState run = new RunStore.RunState();
        // runId xác định theo tuần: chạy lại "start" trong cùng tuần không tạo lần chạy thứ hai (idempotent)
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh"));
        run.runId = "weekly-ops-%d-w%02d".formatted(today.get(java.time.temporal.IsoFields.WEEK_BASED_YEAR),
                today.get(java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR));
        if (STORE.exists(run.runId)) {
            System.out.println("Run " + run.runId + " đã tồn tại: chạy tiếp thay vì lập kế hoạch lần hai");
            resume(STORE.load(run.runId));
            return;
        }
        run.goal = "Xử lý tồn đọng CSKH tuần này: kết luận từng ticket, tạo hoàn tiền cho ca đủ điều kiện, "
                + "soạn trả lời khách, báo cáo cho trưởng bộ phận.";
        run.inputs = INPUTS;
        run.plan = Planner.plan(run.goal, run.inputs);
        List<String> errors = Planner.validate(run.plan);
        if (!errors.isEmpty()) {
            throw new IllegalStateException("Kế hoạch không hợp lệ: " + errors);
        }
        run.status = "PLANNED";
        STORE.event(run, "lập kế hoạch " + run.plan.tasks().size() + " task");   // checkpoint đầu tiên
        System.out.println(run.plan.render());
        resume(run);
    }

    static void resume(RunStore.RunState run) {
        String crashAfter = System.getenv("CRASH_AFTER");
        PlanExecutor executor = new PlanExecutor(run.inputs);
        RunStatus result = executor.execute(run.plan, run.states, new PlanExecutor.Hooks() {
            public Decision approval(PlanTask t) {
                String d = run.decisions.get(t.id());
                if (d == null) {
                    return Decision.PENDING;                       // chưa ai duyệt: đánh dấu chờ, không chặn thread
                }
                return "yes".equals(d) ? Decision.APPROVED : Decision.REJECTED;
            }

            public void checkpoint(Map<String, TaskState> states) {
                STORE.save(run);
                if (crashAfter != null && states.containsKey(crashAfter)
                        && states.get(crashAfter).status == Status.DONE) {
                    System.out.println("  !!! mô phỏng sự cố: tiến trình chết sau checkpoint của " + crashAfter);
                    Runtime.getRuntime().halt(1);                  // chết đột ngột, không chạy finally hay hook
                }
            }

            public void onEvent(String event) {
                System.out.println("  " + event);
                STORE.event(run, event);
            }
        });
        run.status = result.name();
        STORE.event(run, "kết thúc lượt chạy: " + result);
        status(run);
        if (result == RunStatus.PAUSED) {
            run.states.forEach((id, s) -> {
                if (s.status == Status.WAITING_APPROVAL) {
                    System.out.println("Chờ duyệt: approve " + run.runId + " " + id + " yes|no");
                }
            });
        }
    }

    static void approve(String runId, String taskId, String decision) {
        RunStore.RunState run = STORE.load(runId);
        if (!run.states.containsKey(taskId) || run.states.get(taskId).status != Status.WAITING_APPROVAL) {
            throw new IllegalArgumentException(taskId + " không ở trạng thái chờ duyệt");
        }
        run.decisions.put(taskId, decision);
        STORE.event(run, "người duyệt: " + taskId + " = " + decision);
        System.out.println("Đã ghi. Chạy tiếp: resume " + runId);
    }

    static void status(RunStore.RunState run) {
        System.out.println("\nRun " + run.runId + " — " + run.status);
        for (Plan.PlanTask t : run.plan.tasks()) {
            TaskState s = run.states.get(t.id());
            System.out.printf("  %-4s %-17s %-10s lần %d %s%n", t.id(), s == null ? "PENDING" : s.status, t.role(),
                    s == null ? 0 : s.attempts, s == null || s.note.isBlank() ? "" : "(" + s.note + ")");
        }
    }
}
