package com.shopnow.ai.lab06;

import com.anthropic.models.messages.Tool;
import com.shopnow.ai.common.Llm;
import com.shopnow.ai.common.ShopNowData;
import com.shopnow.ai.lab04.OrderTools;

import java.util.List;
import java.util.Map;
import java.util.Scanner;

/**
 * Lab 06 – Agent xử lý ticket CSKH: tự quyết định tra gì, theo thứ tự nào, khi nào tạo yêu cầu hoàn tiền
 * (cần người duyệt) và khi nào chuyển cho nhân viên.
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab06.SupportAgent
 */
public class SupportAgent {

    public static final String SYSTEM = """
            <role>
            Bạn là agent xử lý ticket CSKH của ShopNow. Mục tiêu: giải quyết ticket trong một lần,
            đúng chính sách, và để lại kết quả rõ ràng cho nhân viên đọc lại.
            </role>
            <how_to_work>
            1. Tra đơn hàng và vận chuyển trước khi kết luận điều gì về đơn.
            2. Tra chính sách trước khi nói về quyền lợi; trích mã mục chính sách trong ngoặc vuông.
            3. Nếu chính sách cho phép hoàn tiền và khách yêu cầu, tạo yêu cầu hoàn tiền với số tiền
               không vượt giá trị đơn. Yêu cầu này cần người duyệt; không hứa với khách là đã hoàn.
            4. Nếu thiếu thông tin, khách đe doạ pháp lý, hoặc tình huống ngoài chính sách: chuyển nhân viên.
            </how_to_work>
            <output>
            Kết thúc bằng: (a) câu trả lời gửi khách, dưới 120 từ; (b) một dòng "Ghi chú nội bộ:" tóm tắt
            đã làm gì và còn việc gì cho nhân viên.
            </output>""";

    static Agent.ToolHandler wrap(Tool def) {
        return new Agent.ToolHandler() {
            public Tool definition() {
                return def;
            }

            public String run(Map<String, Object> args) {
                return OrderTools.call(def.name(), args);
            }
        };
    }

    /** Người duyệt trên console; thực tế là màn hình duyệt của nhân viên (bài 3.4). */
    static boolean consoleApprover(String tool, Map<String, Object> args) {
        System.out.print("\n  [DUYỆT?] " + tool + " " + args + " (y/n): ");
        return new Scanner(System.in).nextLine().trim().equalsIgnoreCase("y");
    }

    public static void main(String[] args) {
        Agent agent = new Agent(Llm.MODEL, SYSTEM,
                List.of(wrap(OrderTools.GET_ORDER), wrap(OrderTools.GET_SHIPMENT), wrap(OrderTools.SEARCH_POLICY),
                        SupportAgentTools.CREATE_REFUND, SupportAgentTools.ESCALATE),
                Agent.Limits.defaults(),
                SupportAgent::consoleApprover);

        Agent.Result r = agent.run("""
                <ticket from="Nguyễn Thị Lan">
                Đơn #A1029 hẹn 11/11 mà hôm nay 17/11 vẫn chưa tới. Tôi không cần nữa,
                huỷ và hoàn tiền giúp tôi.
                </ticket>""");

        r.trace().forEach(line -> System.out.println("  " + line));
        System.out.println("\nKết quả: " + r.outcome() + " sau " + r.steps() + " bước | " + r.cost());
        System.out.println(r.answer());
        System.out.println("Yêu cầu hoàn tiền: " + ShopNowData.refunds());
    }
}
