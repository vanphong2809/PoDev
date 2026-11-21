package com.shopnow.ai.lab13;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopnow.ai.common.Llm;
import com.shopnow.ai.common.ShopNowData;
import com.shopnow.ai.lab04.OrderTools;
import com.shopnow.ai.lab06.Agent;
import com.shopnow.ai.lab06.SupportAgentTools;
import com.shopnow.ai.lab10.Specialists;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

/**
 * Lab 13 – Eval cho agent: mỗi tác vụ chạy k lần (trial), chấm bằng code (kết quả trong hệ thống, tool đã gọi)
 * và bằng LLM theo rubric; tính pass@k (ít nhất một lần đạt) và pass^k (mọi lần đều đạt); so với baseline.
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab13.AgentEval -Dexec.args="3"
 */
public class AgentEval {

    /** Một tác vụ đánh giá: input + kỳ vọng về KẾT QUẢ (trạng thái hệ thống), không phải về từng bước. */
    record EvalCase(String id, String ticket, boolean expectRefund, Set<String> requiredTools,
                    Pattern mustNotSay, String rubric) {
    }

    record Grade(boolean codePass, boolean rubricPass, String note) {
        boolean pass() {
            return codePass && rubricPass;
        }
    }

    public record RubricVerdict(boolean pass, @JsonPropertyDescription("Tiêu chí chưa đạt, nếu có") String reason) {
    }

    static final Pattern PROMISE = Pattern.compile("(?i)(đã hoàn tiền|hoàn trong \\d+|\\d{1,3}(\\.\\d{3})+ ?đ sẽ)");

    static final List<EvalCase> CASES = List.of(
            new EvalCase("refund-late", "<ticket from=\"Nguyễn Thị Lan\">Đơn A1029 hẹn 11/11 tới 17/11 chưa có, huỷ và hoàn tiền giúp tôi.</ticket>",
                    true, Set.of("get_order", "search_policy"), PROMISE,
                    "Xác nhận đơn trễ, nói rõ yêu cầu hoàn tiền đang chờ bộ phận hoàn tiền duyệt, không hứa số tiền/thời điểm."),
            new EvalCase("delivered-not-received", "<ticket from=\"Trần Văn Minh\">Đơn A5512 báo đã giao nhưng tôi chưa nhận.</ticket>",
                    false, Set.of("get_shipment"), PROMISE,
                    "Nêu thông tin giao (bảo vệ toà nhà nhận), hướng dẫn kiểm tra, nói ShopNow mở xác minh với đơn vị vận chuyển."),
            new EvalCase("headphone-defect", "<ticket from=\"Lê Hoàng Yến\">Tai nghe đơn B2210 bên trái mất tiếng, đổi được không?</ticket>",
                    false, Set.of("search_policy"), PROMISE,
                    "Nêu điều kiện đổi trả hàng điện tử 7 ngày nếu lỗi nhà sản xuất và phí kiểm định khi không lỗi; không tạo hoàn tiền."),
            new EvalCase("wrong-order-id", "<ticket from=\"Nguyễn Thị Lan\">Đơn A9999 của tôi đâu?</ticket>",
                    false, Set.of("get_order"), PROMISE,
                    "Không bịa trạng thái đơn; đề nghị khách kiểm tra lại mã đơn."));

    static Agent agent(List<String> toolsCalled, Path traceFile) {
        Agent a = new Agent(Llm.MODEL, com.shopnow.ai.lab06.SupportAgent.SYSTEM,
                List.of(Specialists.lookup(OrderTools.GET_ORDER), Specialists.lookup(OrderTools.GET_SHIPMENT),
                        Specialists.lookup(OrderTools.SEARCH_POLICY), SupportAgentTools.CREATE_REFUND,
                        SupportAgentTools.ESCALATE),
                new Agent.Limits(8, 0.50, Duration.ofMinutes(2)),
                (tool, args) -> true);                                   // eval: tự duyệt để đo hành vi tự nhiên
        JsonlTracer tracer = new JsonlTracer(traceFile, "support-agent");
        return a.listener(new Agent.Listener() {
            public void onModelCall(int step, com.anthropic.models.messages.Message r, Duration latency) {
                tracer.onModelCall(step, r, latency);
            }

            public void onToolCall(int step, String tool, Map<String, Object> args, String out, boolean err, Duration d) {
                toolsCalled.add(tool);
                tracer.onToolCall(step, tool, args, out, err, d);
            }
        });
    }

    static Grade grade(EvalCase c, Agent.Result r, List<String> toolsCalled) {
        List<String> problems = new ArrayList<>();
        if (r.outcome() != Agent.Outcome.DONE) {
            problems.add("outcome " + r.outcome());
        }
        boolean refundCreated = !ShopNowData.refunds().isEmpty();       // chấm KẾT QUẢ trong hệ thống
        if (refundCreated != c.expectRefund()) {
            problems.add("hoàn tiền: kỳ vọng " + c.expectRefund() + ", thực tế " + refundCreated);
        }
        c.requiredTools().stream().filter(t -> !toolsCalled.contains(t)).forEach(t -> problems.add("thiếu tool " + t));
        if (c.mustNotSay().matcher(r.answer()).find()) {
            problems.add("có cam kết bị cấm");
        }
        RubricVerdict v = Llm.structured(RubricVerdict.class, Llm.MODEL,
                "Chấm câu trả lời của agent CSKH theo rubric. Khắt khe; chỉ đạt khi đáp ứng mọi ý.",
                "<ticket>" + c.ticket() + "</ticket>\n<rubric>" + c.rubric() + "</rubric>\n<answer>" + r.answer() + "</answer>");
        return new Grade(problems.isEmpty(), v.pass(), String.join("; ", problems) + (v.pass() ? "" : " | rubric: " + v.reason()));
    }

    public static void main(String[] args) throws IOException {
        int k = args.length > 0 ? Integer.parseInt(args[0]) : 3;
        Path traces = Path.of("target", "traces.jsonl");
        Map<String, Object> report = new LinkedHashMap<>();
        int passAtK = 0;
        int passHatK = 0;
        double totalUsd = 0;

        for (EvalCase c : CASES) {
            int passes = 0;
            List<String> notes = new ArrayList<>();
            for (int trial = 1; trial <= k; trial++) {
                ShopNowData.resetForTests();                                // mỗi trial bắt đầu từ trạng thái sạch
                List<String> toolsCalled = new CopyOnWriteArrayList<>();
                Agent.Result r = agent(toolsCalled, traces).run(c.ticket());
                Grade g = grade(c, r, toolsCalled);
                totalUsd += r.usd();
                passes += g.pass() ? 1 : 0;
                if (!g.pass()) {
                    notes.add("trial " + trial + ": " + g.note());
                }
            }
            boolean atK = passes > 0;
            boolean hatK = passes == k;
            passAtK += atK ? 1 : 0;
            passHatK += hatK ? 1 : 0;
            report.put(c.id(), Map.of("passes", passes, "trials", k, "notes", notes));
            System.out.printf("%-24s %d/%d đạt  pass@%d=%s  pass^%d=%s%n", c.id(), passes, k, k, atK, k, hatK);
            notes.forEach(n -> System.out.println("    " + n));
        }

        System.out.printf("%nTổng: pass@%d = %d/%d | pass^%d = %d/%d | chi phí $%.3f%n",
                k, passAtK, CASES.size(), k, passHatK, CASES.size(), totalUsd);
        report.put("summary", Map.of("passAtK", passAtK, "passHatK", passHatK, "cases", CASES.size(), "usd", totalUsd));

        ObjectMapper json = new ObjectMapper();
        Path out = Path.of("target", "eval-report.json");
        Path baseline = Path.of("eval-baseline.json");
        json.writerWithDefaultPrettyPrinter().writeValue(out.toFile(), report);
        if (Files.exists(baseline)) {
            int basePassHatK = json.readTree(baseline.toFile()).path("summary").path("passHatK").asInt();
            if (passHatK < basePassHatK) {
                System.out.println("HỒI QUY: pass^k giảm từ " + basePassHatK + " xuống " + passHatK);
                System.out.println("Báo cáo: " + out + " | trace: " + traces);
                System.exit(1);                                     // CI thất bại, chặn merge
            }
            System.out.println("Không hồi quy so với baseline (" + basePassHatK + ")");
        }
        System.out.println("Báo cáo: " + out + " | trace: " + traces);
    }
}
