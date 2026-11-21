package com.shopnow.ai.lab10;

import com.anthropic.models.messages.Tool;
import com.shopnow.ai.common.Llm;
import com.shopnow.ai.common.ShopNowData;
import com.shopnow.ai.common.ToolSpec;
import com.shopnow.ai.lab06.Agent;
import com.shopnow.ai.lab10.Specialists.Role;
import com.shopnow.ai.lab10.Specialists.TaskContract;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.concurrent.atomic.DoubleAdder;

/**
 * Lab 10 – Multi-agent kiểu orchestrator-worker: lead agent nhận một lô ticket, tự chia việc và giao cho agent
 * chuyên trách qua tool {@code delegate_task}. Gọi nhiều delegate trong một lượt → các worker chạy song song,
 * mỗi worker có context riêng, chỉ trả về bản tóm tắt ngắn cho lead.
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab10.LeadAgent
 */
public class LeadAgent {

    static final String SYSTEM = """
            <role>
            Bạn là trưởng ca CSKH của ShopNow, điều phối một đội agent chuyên trách để xử lý một lô ticket.
            Bạn KHÔNG tự tra cứu; bạn giao việc bằng delegate_task và tổng hợp kết quả.
            </role>
            <team>
            - ORDER_ANALYST: tra đơn, vận chuyển. Rẻ, nhanh.
            - POLICY_EXPERT: tra chính sách, kết luận quyền lợi.
            - REFUND_OPS: tạo yêu cầu hoàn tiền (cần người duyệt). Chỉ giao khi đã có kết luận chính sách.
            - CUSTOMER_WRITER: soạn trả lời khách từ dữ kiện đã có.
            </team>
            <how_to_delegate>
            - Mỗi lần giao: mục tiêu cụ thể, toàn bộ dữ kiện worker cần trong context (worker không thấy gì khác),
              định dạng kết quả, ranh giới (không làm gì).
            - Việc độc lập thì giao song song trong cùng một lượt (gọi nhiều delegate_task một lúc).
            - Không giao lại việc đã có kết quả. Tối đa 3 lần giao cho mỗi ticket.
            </how_to_delegate>
            <output>
            Báo cáo cuối: với mỗi ticket, một dòng "mã ticket | kết luận | hành động đã làm | việc cho nhân viên",
            rồi danh sách trả lời gửi khách.
            </output>""";

    private final DoubleAdder workerUsd = new DoubleAdder();
    private final Agent.Approver approver;

    LeadAgent(Agent.Approver approver) {
        this.approver = approver;
    }

    /** Tool giao việc: chạy một agent chuyên trách với hợp đồng, trả bản tóm tắt cho lead. */
    Agent.ToolHandler delegateTool() {
        Tool def = ToolSpec.named("delegate_task",
                        "Giao một việc cho agent chuyên trách và nhận kết quả tóm tắt. Worker chỉ thấy những gì bạn viết "
                                + "trong objective và context. Gọi nhiều lần trong cùng một lượt để chạy song song.")
                .enumeration("role", "Vai trò worker", Arrays.stream(Role.values()).map(Enum::name).toList())
                .string("objective", "Việc cần làm, một câu cụ thể, có tiêu chí xong")
                .string("context", "Mọi dữ kiện worker cần: nội dung ticket, mã đơn, kết luận trước đó")
                .string("output_format", "Định dạng kết quả mong muốn, ví dụ '3 gạch đầu dòng: trạng thái, ngày hẹn, trễ bao nhiêu ngày'")
                .string("boundaries", "Điều worker không được làm, ví dụ 'không tạo hoàn tiền, không liên hệ khách'")
                .build();
        return new Agent.ToolHandler() {
            public Tool definition() {
                return def;
            }

            public String run(Map<String, Object> a) {
                TaskContract contract = new TaskContract(Role.valueOf((String) a.get("role")),
                        (String) a.get("objective"), (String) a.get("context"),
                        (String) a.get("output_format"), (String) a.get("boundaries"));
                Agent.Result r = Specialists.create(contract.role(), approver).run(contract.render());
                workerUsd.add(r.usd());
                String body = r.outcome() == Agent.Outcome.DONE ? r.answer()
                        : "Worker dừng với " + r.outcome() + "; việc chưa xong. Trace: " + r.trace();
                // giới hạn kết quả trả về lead: lead chỉ cần bản tóm tắt, không cần toàn bộ quá trình
                String clipped = body.length() > 2_000 ? body.substring(0, 2_000) + " …(đã cắt)" : body;
                return "[" + contract.role() + " | " + r.outcome() + " | " + r.steps() + " bước]\n" + clipped;
            }
        };
    }

    Agent.Result run(String batch) {
        Agent lead = new Agent(Llm.MODEL, SYSTEM, List.of(delegateTool()),
                new Agent.Limits(10, 1.50, Duration.ofMinutes(6)), approver);
        return lead.run(batch);
    }

    static boolean consoleApprover(String tool, Map<String, Object> args) {
        System.out.print("\n  [DUYỆT?] " + tool + " " + args + " (y/n): ");
        return new Scanner(System.in).nextLine().trim().equalsIgnoreCase("y");
    }

    public static void main(String[] args) {
        LeadAgent team = new LeadAgent(LeadAgent::consoleApprover);
        Agent.Result r = team.run("""
                <batch>
                <ticket id="T-2001" from="Nguyễn Thị Lan">Đơn A1029 hẹn 11/11 tới nay chưa có, huỷ và hoàn tiền giúp tôi.</ticket>
                <ticket id="T-2002" from="Trần Văn Minh">Đơn A5512 báo đã giao mà tôi chưa nhận được gì.</ticket>
                <ticket id="T-2003" from="Lê Hoàng Yến">Tai nghe đơn B2210 bên trái không có tiếng, đổi được không?</ticket>
                </batch>""");
        System.out.println(String.join("\n", r.trace()));
        System.out.println("\n" + r.outcome() + " | lead: " + r.cost());
        System.out.printf("Chi phí worker: $%.4f | tổng: $%.4f%n", team.workerUsd.sum(), team.workerUsd.sum() + r.usd());
        System.out.println(r.answer());
        System.out.println("Yêu cầu hoàn tiền: " + ShopNowData.refunds());
    }
}
