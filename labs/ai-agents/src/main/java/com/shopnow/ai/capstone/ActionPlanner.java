package com.shopnow.ai.capstone;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.shopnow.ai.common.Llm;
import com.shopnow.ai.common.ShopNowData;
import com.shopnow.ai.lab10.Specialists.Role;
import com.shopnow.ai.lab11.Plan;
import com.shopnow.ai.lab11.Plan.PlanTask;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Capstone – Giai đoạn 2: biến kết luận của agent (văn bản) thành quyết định có cấu trúc, KIỂM TRA bằng code,
 * rồi CODE sinh các task hành động. Không có LLM nào tự quyết định tạo task hoàn tiền.
 */
public final class ActionPlanner {

    public enum Action { HOAN_TIEN, CHI_TRA_LOI, CHUYEN_NGUOI }

    public record Decision(
            @JsonPropertyDescription("Mã ticket, ví dụ T-2001") String ticketId,
            @JsonPropertyDescription("Mã đơn của ticket") String orderId,
            Action action,
            @JsonPropertyDescription("Số tiền hoàn đề xuất (đồng); 0 nếu không hoàn") long amountVnd,
            @JsonPropertyDescription("Căn cứ: mã mục chính sách") String policyRef,
            @JsonPropertyDescription("Lý do ngắn") String reason) {
    }

    public record Decisions(List<Decision> decisions) {
    }

    public record Result(List<PlanTask> tasks, List<String> escalations) {
    }

    private ActionPlanner() {
    }

    public static Result build(Backlog backlog, String conclusionsT3) {
        Decisions extracted = Llm.structured(Decisions.class, Llm.FAST_MODEL,
                "Chuyển kết luận sau thành danh sách quyết định có cấu trúc, đúng như văn bản; không thêm, không suy đoán.",
                "<conclusions>\n" + conclusionsT3 + "\n</conclusions>");
        Map<String, Decision> byTicket = extracted.decisions().stream()
                .collect(Collectors.toMap(Decision::ticketId, Function.identity(), (a, b) -> a));

        List<PlanTask> tasks = new ArrayList<>();
        List<String> escalations = new ArrayList<>();
        List<String> actionIds = new ArrayList<>();
        for (Backlog.Ticket t : backlog.tickets()) {
            Decision d = byTicket.get(t.id());
            String problem = check(t, d);
            if (problem != null) {                                          // kết luận thiếu hoặc sai: không tự làm
                escalations.add(t.id() + ": " + problem);
                continue;
            }
            String reply = "w-" + t.id();
            switch (d.action()) {
                case HOAN_TIEN -> {
                    String refund = "r-" + t.id();
                    tasks.add(new PlanTask(refund, "Tạo hoàn tiền " + d.orderId(), Role.REFUND_OPS,
                            "Tạo yêu cầu hoàn tiền cho đơn " + d.orderId() + ", số tiền " + d.amountVnd()
                                    + " đồng, lý do: " + d.reason() + ", căn cứ " + d.policyRef() + ".",
                            List.of("t3"), "Có mã yêu cầu hoàn tiền cho đơn " + d.orderId() + " ở trạng thái chờ duyệt"));
                    tasks.add(writer(reply, t, d, List.of("t3", refund)));
                    actionIds.addAll(List.of(refund, reply));
                }
                case CHI_TRA_LOI -> {
                    tasks.add(writer(reply, t, d, List.of("t3")));
                    actionIds.add(reply);
                }
                case CHUYEN_NGUOI -> escalations.add(t.id() + ": agent đề xuất chuyển người (" + d.reason() + ")");
            }
        }
        List<String> reportDeps = new ArrayList<>(actionIds);
        reportDeps.add("t3");
        tasks.add(new PlanTask("rep", "Báo cáo tuần cho trưởng bộ phận", Role.REPORTER,
                "Viết báo cáo ngắn: tình hình lô ticket, nguyên nhân nổi bật, việc đã làm, việc cần quản lý quyết định. "
                        + "Không tự đưa ra con số tổng hợp; số liệu chính xác do hệ thống điền.",
                reportDeps, "Báo cáo có phần tình hình, nguyên nhân, việc đã làm, việc cần quyết định"));
        return new Result(tasks, escalations);
    }

    /** Kiểm tra bằng code: ticket có trong lô, đúng đơn của ticket, đơn tồn tại, số tiền trong giới hạn, có căn cứ. */
    static String check(Backlog.Ticket t, Decision d) {
        if (d == null) {
            return "không có kết luận";
        }
        if (!t.orderId().equals(ShopNowData.normalize(d.orderId()))) {
            return "kết luận nhắc đơn " + d.orderId() + " không phải đơn của ticket (" + t.orderId() + ")";
        }
        var order = ShopNowData.order(t.orderId());
        if (order.isEmpty() || !order.get().customerName().equalsIgnoreCase(t.customerName())) {
            return "đơn không tồn tại hoặc không thuộc khách";
        }
        if (d.policyRef() == null || d.policyRef().isBlank()) {
            return "thiếu căn cứ chính sách";
        }
        if (d.action() == Action.HOAN_TIEN && (d.amountVnd() <= 0 || d.amountVnd() > order.get().totalVnd())) {
            return "số tiền hoàn " + d.amountVnd() + " ngoài giới hạn 1.." + order.get().totalVnd();
        }
        return null;
    }

    private static PlanTask writer(String id, Backlog.Ticket t, Decision d, List<String> deps) {
        return new PlanTask(id, "Soạn trả lời " + t.id(), Role.CUSTOMER_WRITER,
                "Soạn trả lời cho khách " + t.customerName() + " (ticket " + t.id() + ", đơn " + t.orderId()
                        + "). Hành động: " + d.action() + ". Căn cứ " + d.policyRef() + ". Lý do: " + d.reason()
                        + ". Nếu có hoàn tiền: nói yêu cầu đang chờ bộ phận hoàn tiền duyệt, kèm mã yêu cầu từ kết quả task trước.",
                deps, "Thư 60–150 từ, đúng tên khách, đúng hành động, không hứa số tiền hay thời điểm hoàn tiền");
    }

    public static Plan merge(Plan phase1, List<PlanTask> phase2) {
        List<PlanTask> all = new ArrayList<>(phase1.tasks());
        all.addAll(phase2);
        return new Plan(phase1.goal(), all);
    }
}
