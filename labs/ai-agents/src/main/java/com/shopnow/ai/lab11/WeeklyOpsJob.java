package com.shopnow.ai.lab11;

import com.shopnow.ai.common.ShopNowData;
import com.shopnow.ai.lab11.Plan.PlanTask;
import com.shopnow.ai.lab11.PlanExecutor.Decision;
import com.shopnow.ai.lab11.PlanExecutor.RunStatus;
import com.shopnow.ai.lab11.PlanExecutor.TaskState;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;

/**
 * Lab 11 – Công việc định kỳ đã lên kế hoạch: mục tiêu → planner lập DAG → validator → người duyệt kế hoạch →
 * thực thi song song theo phụ thuộc, kiểm chứng từng task → lập lại kế hoạch một lần nếu có task hỏng.
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab11.WeeklyOpsJob
 */
public class WeeklyOpsJob {

    static final String GOAL = "Xử lý tồn đọng CSKH tuần 46: kết luận từng ticket, tạo hoàn tiền cho ca đủ điều kiện, "
            + "soạn trả lời khách, và báo cáo cho trưởng bộ phận.";

    static final String INPUTS = """
            Ticket tồn đọng:
            - T-2001 (Nguyễn Thị Lan): đơn A1029 hẹn 11/11 chưa tới, muốn huỷ và hoàn tiền.
            - T-2002 (Trần Văn Minh): đơn A5512 báo đã giao nhưng chưa nhận.
            - T-2003 (Lê Hoàng Yến): tai nghe đơn B2210 bên trái mất tiếng, muốn đổi.
            Ngày hôm nay: 2026-11-17.""";

    static final Scanner IN = new Scanner(System.in);

    static boolean ask(String question) {
        System.out.print(question + " (y/n): ");
        return IN.nextLine().trim().equalsIgnoreCase("y");
    }

    static RunStatus runPlan(Plan plan, Map<String, TaskState> states) {
        List<String> errors = Planner.validate(plan);
        if (!errors.isEmpty()) {
            throw new IllegalStateException("Kế hoạch không hợp lệ: " + errors);
        }
        System.out.println(plan.render());
        if (!ask("Duyệt kế hoạch này?")) {
            return RunStatus.FAILED;
        }
        return new PlanExecutor(INPUTS).execute(plan, states, new PlanExecutor.Hooks() {
            public Decision approval(PlanTask t) {
                return ask("  [DUYỆT TASK] " + t.id() + " " + t.title() + " — " + t.instructions())
                        ? Decision.APPROVED : Decision.REJECTED;
            }

            public void checkpoint(Map<String, TaskState> s) {
                // lab12 lưu xuống đĩa ở đây
            }
        });
    }

    public static void main(String[] args) {
        Plan plan = Planner.plan(GOAL, INPUTS);
        Map<String, TaskState> states = new LinkedHashMap<>();
        RunStatus status = runPlan(plan, states);

        if (status == RunStatus.FAILED && states.values().stream().anyMatch(s -> s.status != PlanExecutor.Status.DONE)) {
            System.out.println("\nCó task không hoàn thành → lập lại kế hoạch cho phần còn lại");
            Plan recovery = Planner.replan(plan, states, INPUTS);
            Map<String, TaskState> recoveryStates = new LinkedHashMap<>();
            status = runPlan(recovery, recoveryStates);
            states.putAll(recoveryStates);
        }

        System.out.println("\nKết quả: " + status);
        states.forEach((id, s) -> System.out.println(id + " " + s.status + (s.note.isBlank() ? "" : " (" + s.note + ")")));
        states.entrySet().stream().reduce((a, b) -> b).ifPresent(last ->
                System.out.println("\nKết quả task cuối:\n" + last.getValue().output));
        System.out.println("Yêu cầu hoàn tiền đã tạo: " + ShopNowData.refunds());
    }
}
