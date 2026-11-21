package com.shopnow.ai.capstone;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopnow.ai.lab11.Plan;
import com.shopnow.ai.lab11.Plan.PlanTask;
import com.shopnow.ai.lab11.PlanExecutor;
import com.shopnow.ai.lab11.PlanExecutor.Decision;
import com.shopnow.ai.lab11.PlanExecutor.RunStatus;
import com.shopnow.ai.lab11.PlanExecutor.Status;
import com.shopnow.ai.lab11.PlanExecutor.TaskState;
import com.shopnow.ai.lab11.Planner;
import com.shopnow.ai.lab12.RunStore;
import com.shopnow.ai.lab12.RunStore.RunState;
import com.shopnow.ai.lab13.JsonlTracer;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.util.List;
import java.util.Map;

/**
 * Capstone – ShopNow AI Work Orchestrator: tự động xử lý lô ticket tồn đọng hằng tuần theo kế hoạch đã duyệt.
 *
 * <pre>
 *  Giai đoạn 1 (phân tích): kế hoạch MẪU đã review trong repo (plans/weekly-backlog-analysis.json):
 *      t1 tra đơn ─┐
 *      t2 chính sách ─┴─► t3 kết luận hành động
 *  Giai đoạn 2 (hành động): CODE đọc kết luận t3 (structured output), kiểm tra, rồi sinh task:
 *      r-* hoàn tiền (cần người duyệt) ─► w-* soạn trả lời ─► rep báo cáo
 *  Mọi thứ đi qua: ModelGateway (ngân sách, công tắc, fallback, bulkhead), RunStore (chạy tiếp sau sự cố),
 *  duyệt bất đồng bộ, Outbox (gửi khách đúng một lần), JsonlTracer (một trace cho cả run).
 * </pre>
 *
 * <p>Lệnh (-Dexec.args="..."): start | status &lt;runId&gt; | approve &lt;runId&gt; &lt;taskId&gt; yes|no | resume &lt;runId&gt;
 * <br>Biến môi trường: SHOPNOW_AGENTS_ENABLED=false (công tắc tắt), CRASH_AFTER=t3 (mô phỏng sự cố).
 */
public class WorkOrchestrator {

    static final double RUN_BUDGET_USD = 3.00;
    static final int MAX_CONCURRENT_MODEL_CALLS = 6;
    static final ObjectMapper JSON = new ObjectMapper();
    static final RunStore STORE = new RunStore(Path.of("target", "orchestrator", "runs"));

    public static void main(String[] args) throws IOException {
        String cmd = args.length > 0 ? args[0] : "start";
        switch (cmd) {
            case "start" -> start(Backlog.sample());
            case "status" -> printStatus(STORE.load(args[1]));
            case "approve" -> approve(args[1], args[2], args[3]);
            case "resume" -> resume(STORE.load(args[1]));
            default -> System.out.println("Lệnh: start | status <runId> | approve <runId> <taskId> yes|no | resume <runId>");
        }
    }

    // ------------------------------------------------------------------ khởi tạo run (idempotent theo tuần)

    static void start(Backlog backlog) throws IOException {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        String runId = "orchestrator-%d-w%02d".formatted(today.get(IsoFields.WEEK_BASED_YEAR),
                today.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
        if (STORE.exists(runId)) {
            System.out.println(runId + " đã tồn tại: chạy tiếp thay vì tạo run thứ hai");
            resume(STORE.load(runId));
            return;
        }
        RunState run = new RunState();
        run.runId = runId;
        run.goal = "Xử lý lô ticket tồn đọng tuần này";
        run.inputs = backlog.render();
        run.inputJson = JSON.writeValueAsString(backlog);
        run.plan = loadTemplate("/plans/weekly-backlog-analysis.json");      // kế hoạch mẫu: đã review, không cần planner
        List<String> errors = Planner.validate(run.plan);
        if (!errors.isEmpty()) {
            throw new IllegalStateException("Kế hoạch mẫu không hợp lệ: " + errors);
        }
        run.status = "PLANNED";
        STORE.event(run, "tạo run, " + backlog.tickets().size() + " ticket, ngân sách $" + RUN_BUDGET_USD);
        resume(run);
    }

    // ------------------------------------------------------------------ chạy / chạy tiếp

    static void resume(RunState run) throws IOException {
        if (!ModelGateway.enabled()) {
            System.out.println("Công tắc đang TẮT (SHOPNOW_AGENTS_ENABLED=false): không chạy. Trạng thái giữ nguyên.");
            return;
        }
        Backlog backlog = JSON.readValue(run.inputJson, Backlog.class);
        ModelGateway gateway = new ModelGateway(RUN_BUDGET_USD, run.spentUsd, MAX_CONCURRENT_MODEL_CALLS,
                e -> STORE.event(run, e));
        Path traceFile = Path.of("target", "orchestrator", "traces", run.runId + ".jsonl");
        PlanExecutor executor = new PlanExecutor(run.inputs, agent -> agent
                .listener(new JsonlTracer(traceFile, "worker", run.runId, agent.model()))   // một trace cho cả run
                .caller(p -> gateway.create(agent.model(), p)));                           // mọi lời gọi qua gateway
        PlanExecutor.Hooks hooks = hooks(run, gateway);

        RunStatus result = executor.execute(run.plan, run.states, hooks);

        if (result == RunStatus.COMPLETED && run.phase == 1) {
            // Giai đoạn 2: code sinh task hành động từ kết luận t3 đã kiểm chứng
            ActionPlanner.Result actions = ActionPlanner.build(backlog, run.states.get("t3").output);
            run.plan = ActionPlanner.merge(run.plan, actions.tasks());
            run.escalations.addAll(actions.escalations());
            run.phase = 2;
            List<String> errors = Planner.validate(run.plan);
            if (!errors.isEmpty()) {
                throw new IllegalStateException("Kế hoạch giai đoạn 2 không hợp lệ: " + errors);
            }
            STORE.event(run, "giai đoạn 2: " + actions.tasks().size() + " task, " + actions.escalations().size() + " chuyển người");
            System.out.println(run.plan.render());
            result = executor.execute(run.plan, run.states, hooks);
        }

        if (run.phase == 2) {
            enqueueReplies(run, backlog);              // cả khi PAUSED/FAILED: thư đã xong vẫn vào outbox, không trùng
        }
        run.spentUsd = gateway.spentUsd();
        run.status = result.name();
        STORE.event(run, "kết thúc lượt chạy: " + result + String.format(", đã dùng $%.3f", run.spentUsd)
                + ", gọi model " + gateway.callsByModel());
        printStatus(run);
        if (result == RunStatus.PAUSED) {
            run.states.forEach((id, s) -> {
                if (s.status == Status.WAITING_APPROVAL) {
                    System.out.println("Chờ duyệt: approve " + run.runId + " " + id + " yes|no  — " + run.plan.task(id).instructions());
                }
            });
        }
        if (result != RunStatus.PAUSED && run.phase == 2) {
            printReport(run);
        }
    }

    static PlanExecutor.Hooks hooks(RunState run, ModelGateway gateway) {
        String crashAfter = System.getenv("CRASH_AFTER");
        return new PlanExecutor.Hooks() {
            public Decision approval(PlanTask t) {
                String d = run.decisions.get(t.id());
                return d == null ? Decision.PENDING : "yes".equals(d) ? Decision.APPROVED : Decision.REJECTED;
            }

            public void checkpoint(Map<String, TaskState> states) {
                run.spentUsd = gateway.spentUsd();                        // ngân sách lưu bền cùng trạng thái
                STORE.save(run);
                if (crashAfter != null && states.containsKey(crashAfter) && states.get(crashAfter).status == Status.DONE) {
                    System.out.println("  !!! mô phỏng sự cố sau checkpoint của " + crashAfter);
                    Runtime.getRuntime().halt(1);
                }
            }

            public void onEvent(String event) {
                System.out.println("  " + event);
                STORE.event(run, event);
            }
        };
    }

    /** Mỗi thư đã soạn xong vào outbox với khoá run:task: chạy lại bao nhiêu lần cũng không gửi trùng. */
    static void enqueueReplies(RunState run, Backlog backlog) {
        Outbox outbox = new Outbox(Path.of("target", "orchestrator", "outbox", run.runId + ".jsonl"));
        for (PlanTask t : run.plan.tasks()) {
            TaskState s = run.states.get(t.id());
            if (t.id().startsWith("w-") && s != null && s.status == Status.DONE) {
                String ticketId = t.id().substring(2);
                if (outbox.enqueue(run.runId + ":" + t.id(), ticketId, s.output)) {
                    STORE.event(run, "outbox: trả lời " + ticketId);
                }
            }
        }
    }

    // ------------------------------------------------------------------ duyệt, trạng thái, báo cáo

    static void approve(String runId, String taskId, String decision) {
        RunState run = STORE.load(runId);
        TaskState s = run.states.get(taskId);
        if (s == null || s.status != Status.WAITING_APPROVAL) {
            throw new IllegalArgumentException(taskId + " không ở trạng thái chờ duyệt");
        }
        run.decisions.put(taskId, decision);
        STORE.event(run, "người duyệt: " + taskId + " = " + decision);
        System.out.println("Đã ghi. Chạy tiếp: resume " + runId);
    }

    static void printStatus(RunState run) {
        System.out.println("\nRun " + run.runId + " — " + run.status + " (giai đoạn " + run.phase + String.format(", $%.3f)", run.spentUsd));
        for (PlanTask t : run.plan.tasks()) {
            TaskState s = run.states.get(t.id());
            System.out.printf("  %-9s %-17s %-16s %s%n", t.id(), s == null ? "PENDING" : s.status, t.role(),
                    s == null || s.note.isBlank() ? "" : "(" + s.note + ")");
        }
        run.escalations.forEach(e -> System.out.println("  chuyển người: " + e));
    }

    /** Số liệu báo cáo do CODE đếm từ trạng thái run; LLM chỉ viết phần nhận định. */
    static void printReport(RunState run) {
        long refunds = count(run, "r-", Status.DONE);
        long rejected = count(run, "r-", Status.REJECTED);
        long replies = count(run, "w-", Status.DONE);
        long failed = run.states.values().stream().filter(s -> s.status == Status.FAILED || s.status == Status.SKIPPED).count();
        System.out.println("\n===== BÁO CÁO " + run.runId + " =====");
        System.out.printf("Yêu cầu hoàn tiền đã tạo (chờ bộ phận hoàn tiền duyệt): %d | bị từ chối: %d%n", refunds, rejected);
        System.out.printf("Thư trả lời đã xếp vào outbox: %d | chuyển nhân viên: %d | task lỗi/bỏ qua: %d%n",
                replies, run.escalations.size(), failed);
        System.out.printf("Chi phí: $%.3f / ngân sách $%.2f%n", run.spentUsd, RUN_BUDGET_USD);
        TaskState rep = run.states.get("rep");
        System.out.println(rep != null && rep.status == Status.DONE ? "\nNhận định:\n" + rep.output : "(chưa có nhận định)");
    }

    static long count(RunState run, String prefix, Status status) {
        return run.states.entrySet().stream()
                .filter(e -> e.getKey().startsWith(prefix) && e.getValue().status == status).count();
    }

    static Plan loadTemplate(String resource) {
        try (InputStream in = WorkOrchestrator.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalArgumentException("Không có kế hoạch mẫu " + resource);
            }
            return JSON.readValue(in, Plan.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
