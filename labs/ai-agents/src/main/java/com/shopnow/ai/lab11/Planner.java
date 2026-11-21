package com.shopnow.ai.lab11;

import com.shopnow.ai.common.Llm;
import com.shopnow.ai.lab11.PlanExecutor.TaskState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Lab 11 – Planner (LLM lập kế hoạch có cấu trúc) và validator (code kiểm tra kế hoạch trước khi tốn tiền chạy). */
public final class Planner {

    static final String SYSTEM = """
            Bạn lập kế hoạch công việc cho đội agent CSKH của ShopNow. Chỉ lập kế hoạch, không tự làm.
            Vai trò có sẵn:
            - ORDER_ANALYST: tra đơn và vận chuyển (có tool).
            - POLICY_EXPERT: tra chính sách, kết luận quyền lợi (có tool).
            - REFUND_OPS: tạo yêu cầu hoàn tiền chờ duyệt cho MỘT đơn (có tool, cần người duyệt).
            - CUSTOMER_WRITER: soạn trả lời khách từ dữ kiện của các task trước.
            - REPORTER: viết báo cáo tổng hợp cho trưởng bộ phận.
            Nguyên tắc:
            - Mỗi task một việc, một vai trò; chỉ dẫn đủ để làm độc lập (worker chỉ thấy chỉ dẫn và kết quả các task phụ thuộc).
            - Việc độc lập thì không phụ thuộc nhau, để chạy song song.
            - Hoàn tiền chỉ sau khi đã có kết luận chính sách cho đơn đó; mỗi đơn một task REFUND_OPS.
            - Tiêu chí kiểm chứng cụ thể, kiểm tra được bằng cách đọc kết quả.
            - Từ 2 đến 10 task.""";

    private Planner() {
    }

    public static Plan plan(String goal, String inputs) {
        return Llm.structured(Plan.class, Llm.MODEL, SYSTEM,
                "<goal>" + goal + "</goal>\n<inputs>\n" + inputs + "\n</inputs>");
    }

    /** Lập lại kế hoạch cho phần còn lại khi có task thất bại: giữ kết quả đã xong, tránh làm lại. */
    public static Plan replan(Plan original, Map<String, TaskState> states, String inputs) {
        StringBuilder done = new StringBuilder();
        original.tasks().forEach(t -> {
            TaskState s = states.get(t.id());
            done.append("- ").append(t.id()).append(" ").append(t.title()).append(": ").append(s.status)
                    .append(s.status == PlanExecutor.Status.DONE ? " → " + s.output : " (" + s.note + ")").append('\n');
        });
        return Llm.structured(Plan.class, Llm.MODEL, SYSTEM + """

                Đây là lần LẬP LẠI kế hoạch: một số task đã xong, một số thất bại hoặc bị từ chối.
                Chỉ lập task cho phần còn thiếu để đạt mục tiêu, dùng mã mới (r1, r2, ...), không lặp việc đã xong.
                Nếu một hành động bị người duyệt từ chối, không lập lại hành động đó; thay bằng việc báo cho nhân viên.""",
                "<goal>" + original.goal() + "</goal>\n<inputs>\n" + inputs + "\n</inputs>\n<progress>\n" + done + "</progress>");
    }

    /** Kiểm tra bằng code: mã trùng, phụ thuộc không tồn tại, vòng lặp, quá nhiều task, thiếu tiêu chí. */
    public static List<String> validate(Plan plan) {
        List<String> errors = new ArrayList<>();
        if (plan.tasks() == null || plan.tasks().isEmpty() || plan.tasks().size() > 10) {
            errors.add("Số task phải từ 1 tới 10");
            return errors;
        }
        Set<String> ids = new HashSet<>();
        for (Plan.PlanTask t : plan.tasks()) {
            if (!ids.add(t.id())) {
                errors.add("Trùng mã task " + t.id());
            }
            if (t.acceptanceCriteria() == null || t.acceptanceCriteria().isBlank()) {
                errors.add(t.id() + " thiếu tiêu chí kiểm chứng");
            }
        }
        for (Plan.PlanTask t : plan.tasks()) {
            for (String d : t.dependsOn()) {
                if (!ids.contains(d)) {
                    errors.add(t.id() + " phụ thuộc task không tồn tại: " + d);
                }
                if (d.equals(t.id())) {
                    errors.add(t.id() + " phụ thuộc chính nó");
                }
            }
        }
        if (errors.isEmpty() && hasCycle(plan)) {
            errors.add("Kế hoạch có vòng phụ thuộc");
        }
        return errors;
    }

    /** Thuật toán Kahn: nếu không xếp được mọi task theo thứ tự topo thì có vòng. */
    static boolean hasCycle(Plan plan) {
        Map<String, Integer> inDegree = new HashMap<>();
        Map<String, List<String>> dependents = new HashMap<>();
        plan.tasks().forEach(t -> {
            inDegree.put(t.id(), t.dependsOn().size());
            t.dependsOn().forEach(d -> dependents.computeIfAbsent(d, k -> new ArrayList<>()).add(t.id()));
        });
        Deque<String> queue = new ArrayDeque<>();
        inDegree.forEach((id, deg) -> {
            if (deg == 0) {
                queue.add(id);
            }
        });
        int visited = 0;
        while (!queue.isEmpty()) {
            String id = queue.poll();
            visited++;
            for (String next : dependents.getOrDefault(id, List.of())) {
                if (inDegree.merge(next, -1, Integer::sum) == 0) {
                    queue.add(next);
                }
            }
        }
        return visited != plan.tasks().size();
    }
}
