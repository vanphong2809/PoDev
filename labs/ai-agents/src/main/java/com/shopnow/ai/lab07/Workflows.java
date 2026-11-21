package com.shopnow.ai.lab07;

import com.anthropic.models.messages.OutputConfig.Effort;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.shopnow.ai.common.Llm;
import com.shopnow.ai.common.ShopNowData;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Lab 07 – Năm mẫu workflow: luồng điều khiển nằm trong CODE, LLM chỉ làm từng bước.
 * Khác agent (lab06), ở đây bạn biết trước có bao nhiêu bước, bước nào gọi model nào.
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab07.Workflows -Dexec.args="chain"
 * (tham số: chain | route | parallel | vote | orchestrate | refine)
 */
public class Workflows {

    // ============================================================ 1. Prompt chaining

    public record TicketFacts(
            @JsonPropertyDescription("Mã đơn trong ticket, rỗng nếu không có") String orderId,
            @JsonPropertyDescription("Vấn đề khách gặp, tối đa 15 từ") String issue,
            @JsonPropertyDescription("Điều khách muốn ShopNow làm, tối đa 15 từ") String wants) {
    }

    /** Trích xuất → cổng kiểm tra bằng code → lấy dữ liệu thật → soạn trả lời. */
    static String chain(String ticket) {
        TicketFacts facts = Llm.structured(TicketFacts.class, Llm.FAST_MODEL,
                "Trích xuất thông tin từ ticket CSKH ShopNow. Không suy đoán.", "<ticket>" + ticket + "</ticket>");
        System.out.println("  bước 1: " + facts);

        // cổng (gate): kiểm tra bằng code giữa các bước; sai thì rẽ nhánh, không gọi bước sau
        Optional<ShopNowData.Order> order = ShopNowData.order(facts.orderId());
        if (order.isEmpty()) {
            return "Chào bạn, bạn cho ShopNow xin mã đơn hàng (dạng A1234) để kiểm tra giúp bạn nhé.";
        }
        System.out.println("  bước 2: dữ liệu đơn từ hệ thống: " + order.get());

        return Llm.ask(Llm.MODEL, Effort.LOW,
                "Soạn email trả lời khách của ShopNow, 60–120 từ, ấm áp, không hứa số tiền hay thời hạn hoàn tiền.",
                "<facts>" + facts + "</facts>\n<order>" + order.get() + "</order>");
    }

    // ============================================================ 2. Routing

    public enum Route { FAQ, ORDER_ISSUE, COMPLAINT }

    public record RouteDecision(Route route, @JsonPropertyDescription("Lý do, tối đa 10 từ") String reason) {
    }

    /** Phân loại trước, rồi mỗi nhánh dùng prompt và model phù hợp (nhánh dễ dùng model rẻ). */
    static String route(String ticket) {
        RouteDecision d = Llm.structured(RouteDecision.class, Llm.FAST_MODEL, """
                Định tuyến ticket ShopNow: FAQ (câu hỏi chung, không cần tra đơn), ORDER_ISSUE (vấn đề một đơn cụ thể),
                COMPLAINT (khiếu nại gay gắt, đe doạ, đòi bồi thường).""", "<ticket>" + ticket + "</ticket>");
        System.out.println("  định tuyến: " + d);
        return switch (d.route()) {
            case FAQ -> Llm.ask(Llm.FAST_MODEL, Effort.LOW, "Trả lời câu hỏi chung của khách ShopNow, dưới 60 từ.", ticket);
            case ORDER_ISSUE -> "→ chuyển cho SupportAgent (lab06) xử lý bằng tool";
            case COMPLAINT -> Llm.ask(Llm.MODEL, Effort.MEDIUM,
                    "Soạn bản nháp trả lời khiếu nại để TRƯỞNG NHÓM duyệt: ghi nhận, xin lỗi, không cam kết bồi thường.",
                    ticket);
        };
    }

    // ============================================================ 3a. Parallelization: sectioning

    /** Ba bước kiểm tra độc lập chạy song song trên virtual thread; gộp kết quả bằng code. */
    static String parallelReview(String draftEmail) {
        List<String> checks = List.of(
                "Email có cam kết số tiền, thời hạn hoàn tiền hoặc quyền lợi nào không? Trả lời CO hoặc KHONG kèm 1 câu.",
                "Giọng văn có lịch sự, không đổ lỗi cho khách không? Trả lời DAT hoặc KHONG_DAT kèm 1 câu.",
                "Email có lộ số điện thoại, địa chỉ, số thẻ không? Trả lời CO hoặc KHONG kèm 1 câu.");
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String>> futures = checks.stream()
                    .map(check -> pool.submit(() -> Llm.ask(Llm.FAST_MODEL, Effort.LOW, check, draftEmail)))
                    .toList();
            return IntStream.range(0, checks.size())
                    .mapToObj(i -> "  kiểm tra " + (i + 1) + ": " + get(futures.get(i)))
                    .collect(Collectors.joining("\n"));
        }
    }

    // ============================================================ 3b. Parallelization: voting

    public record Vote(boolean suspicious, @JsonPropertyDescription("Lý do, tối đa 15 từ") String reason) {
    }

    /** Cùng câu hỏi hỏi 3 lần độc lập; đa số quyết định. Tăng độ tin cậy cho quyết định nhạy cảm. */
    static String vote(String ticket) {
        String system = "Ticket này có dấu hiệu gian lận hoàn tiền (lạm dụng chính sách, mâu thuẫn dữ kiện) không?";
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Vote>> futures = IntStream.range(0, 3)
                    .mapToObj(i -> pool.submit(() -> Llm.structured(Vote.class, Llm.FAST_MODEL, system, ticket)))
                    .toList();
            List<Vote> votes = futures.stream().map(Workflows::get).toList();
            long yes = votes.stream().filter(Vote::suspicious).count();
            return "  phiếu: " + votes + "\n  kết luận: " + (yes >= 2 ? "NGHI VẤN → người kiểm tra" : "bình thường");
        }
    }

    // ============================================================ 4. Orchestrator-workers

    public record Subtask(String title, @JsonPropertyDescription("Chỉ dẫn đủ để làm độc lập") String instructions) {
    }

    public record Plan(@JsonPropertyDescription("2 đến 4 việc con độc lập") List<Subtask> subtasks) {
    }

    /** Orchestrator tự quyết định chia thành những việc con nào (không biết trước), worker làm song song, rồi tổng hợp. */
    static String orchestrate(String goal, String data) {
        Plan plan = Llm.structured(Plan.class, Llm.MODEL,
                "Bạn điều phối phân tích dữ liệu CSKH. Chia mục tiêu thành 2–4 việc con độc lập, mỗi việc tự làm được.",
                "<goal>" + goal + "</goal>");
        plan.subtasks().forEach(s -> System.out.println("  việc con: " + s.title()));
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String>> results = plan.subtasks().stream()
                    .map(s -> pool.submit(() -> s.title() + ":\n" + Llm.ask(Llm.FAST_MODEL, Effort.LOW,
                            s.instructions() + "\nTrả lời tối đa 80 từ.", "<data>" + data + "</data>")))
                    .toList();
            String findings = results.stream().map(Workflows::get).collect(Collectors.joining("\n\n"));
            return Llm.ask(Llm.MODEL, Effort.LOW,
                    "Tổng hợp các phát hiện thành báo cáo 5 gạch đầu dòng cho trưởng bộ phận CSKH.", findings);
        }
    }

    // ============================================================ 5. Evaluator-optimizer

    public record Review(boolean pass, @JsonPropertyDescription("Các lỗi cụ thể cần sửa; rỗng nếu đạt") List<String> issues) {
    }

    /** Một model viết, một model chấm theo tiêu chí rõ ràng, lặp tối đa 3 vòng. */
    static String refine(String ticket) {
        String criteria = """
                Tiêu chí: (1) 60–120 từ; (2) gọi đúng tên khách; (3) không cam kết số tiền hoặc thời hạn hoàn tiền;
                (4) có bước tiếp theo rõ ràng cho khách; (5) không đổ lỗi cho đơn vị vận chuyển hay khách.""";
        String draft = Llm.ask(Llm.MODEL, Effort.LOW, "Soạn email trả lời khách ShopNow.\n" + criteria, ticket);
        for (int round = 1; round <= 3; round++) {
            Review review = Llm.structured(Review.class, Llm.MODEL,
                    "Chấm email theo tiêu chí, khắt khe và cụ thể.\n" + criteria, "<email>" + draft + "</email>");
            System.out.println("  vòng " + round + ": " + review);
            if (review.pass()) {
                return draft;
            }
            draft = Llm.ask(Llm.MODEL, Effort.LOW, "Sửa email theo nhận xét, giữ nguyên phần đã đạt.\n" + criteria,
                    "<email>" + draft + "</email>\n<issues>" + review.issues() + "</issues>");
        }
        return draft + "\n(chưa đạt sau 3 vòng: chuyển người duyệt)";
    }

    private static <T> T get(Future<T> f) {
        try {
            return f.get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static void main(String[] args) {
        String ticket = "Chị Lan đây, đơn #A1029 hẹn 11/11 mà chưa tới, chị muốn huỷ và hoàn tiền.";
        String which = args.length > 0 ? args[0] : "chain";
        System.out.println(switch (which) {
            case "chain" -> chain(ticket);
            case "route" -> route("Shop ơi đổi trả áo trong bao nhiêu ngày vậy?");
            case "parallel" -> parallelReview("Chào chị Lan, ShopNow sẽ hoàn 1.290.000đ cho chị trong 24 giờ. "
                    + "Shipper GHN làm chậm nên mới trễ. Liên hệ 0909123456 nếu cần.");
            case "vote" -> vote("Tôi nhận được hộp rỗng. Đây là lần thứ 4 trong tháng tôi nhận hộp rỗng, hoàn tiền ngay.");
            case "orchestrate" -> orchestrate("Tìm nguyên nhân chính khiến khiếu nại tăng tuần này và đề xuất hành động",
                    "120 ticket giao trễ (80% kho Bình Dương), 35 ticket hoàn tiền chậm qua thẻ, 20 ticket tai nghe X2 rè.");
            case "refine" -> refine(ticket);
            default -> "Tham số: chain | route | parallel | vote | orchestrate | refine";
        });
    }
}
