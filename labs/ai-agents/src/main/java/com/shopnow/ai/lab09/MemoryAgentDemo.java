package com.shopnow.ai.lab09;

import com.shopnow.ai.common.Llm;
import com.shopnow.ai.lab04.OrderTools;
import com.shopnow.ai.lab06.Agent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lab 09 – Hai phiên hỗ trợ cùng một khách: phiên 1 agent học được điều đáng nhớ, phiên 2 (context mới tinh) dùng lại.
 * Context của mỗi phiên vẫn nhỏ; "trí nhớ" nằm ngoài context và được nạp đúng lúc qua tool.
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab09.MemoryAgentDemo
 */
public class MemoryAgentDemo {

    static final String SYSTEM = """
            Bạn là agent CSKH của ShopNow.
            Đầu mỗi ticket: đọc ghi chú về khách bằng memory_read và tôn trọng các ghi chú đó.
            Trong ticket: nếu biết thêm một sự thật bền vững về khách (kênh liên lạc ưa thích, ràng buộc lặp lại),
            lưu bằng memory_save. Không lưu chi tiết tạm thời của ticket.
            Trả lời khách ngắn gọn, dưới 80 từ.""";

    static Agent agent(CustomerMemory memory, String ticketId) {
        List<Agent.ToolHandler> tools = new ArrayList<>(memory.tools(ticketId));
        tools.add(new Agent.ToolHandler() {
            public com.anthropic.models.messages.Tool definition() {
                return OrderTools.GET_ORDER;
            }

            public String run(Map<String, Object> args) {
                return OrderTools.call("get_order", args);
            }
        });
        return new Agent(Llm.MODEL, SYSTEM, tools, Agent.Limits.defaults(), (t, a) -> true);
    }

    public static void main(String[] args) {
        CustomerMemory memory = new CustomerMemory(Path.of("target", "memory"), "C001");

        Agent.Result s1 = agent(memory, "T-1001").run("""
                <ticket from="Nguyễn Thị Lan">Đơn A1029 sao chưa tới? Đừng gọi điện cho tôi, tôi đi làm cả ngày,
                có gì nhắn email thôi nhé.</ticket>""");
        System.out.println("PHIÊN 1:\n" + s1.answer() + "\n" + String.join("\n", s1.trace()));

        Agent.Result s2 = agent(memory, "T-1002").run("""
                <ticket from="Nguyễn Thị Lan">Shop liên hệ giúp tôi đổi địa chỉ giao đơn A1029 nhé.</ticket>""");
        System.out.println("\nPHIÊN 2:\n" + s2.answer() + "\n" + String.join("\n", s2.trace()));
        System.out.println("\nGhi chú đang lưu: " + memory.all());
    }
}
