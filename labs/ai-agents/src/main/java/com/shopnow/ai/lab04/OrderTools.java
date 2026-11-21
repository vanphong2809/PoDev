package com.shopnow.ai.lab04;

import com.anthropic.models.messages.Tool;
import com.shopnow.ai.common.Policies;
import com.shopnow.ai.common.ShopNowData;
import com.shopnow.ai.common.ToolSpec;

import java.text.NumberFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Lab 04 – Bộ tool tra cứu cho trợ lý CSKH. Mỗi tool: tên rõ, mô tả nói KHI NÀO dùng,
 * tham số ít và chặt, kết quả là văn bản có ý nghĩa (tên, trạng thái, ngày) thay vì JSON thô.
 */
public final class OrderTools {

    public static final Tool GET_ORDER = ToolSpec.named("get_order",
                    "Tra thông tin một đơn hàng ShopNow: sản phẩm, giá trị, trạng thái, ngày hẹn giao, "
                            + "phương thức thanh toán. Dùng khi khách nhắc tới một mã đơn cụ thể.")
            .string("order_id", "Mã đơn, ví dụ A1029 (có hoặc không có dấu #)")
            .build();

    public static final Tool GET_SHIPMENT = ToolSpec.named("get_shipment",
                    "Tra hành trình vận chuyển của một đơn: đơn vị vận chuyển, lần quét gần nhất, ngày giao "
                            + "thực tế. Dùng khi khách hỏi đơn đang ở đâu, bao giờ tới, hoặc báo chưa nhận hàng.")
            .string("order_id", "Mã đơn, ví dụ A1029")
            .build();

    public static final Tool SEARCH_POLICY = ToolSpec.named("search_policy",
                    "Tìm trong chính sách chính thức của ShopNow (đổi trả, giao hàng, hoàn tiền, bảo hành). "
                            + "Luôn dùng trước khi trả lời khách về quyền lợi, thời hạn, phí. "
                            + "Trả về tối đa 2 mục liên quan nhất kèm mã mục để trích dẫn.")
            .string("query", "Từ khoá tiếng Việt ngắn, ví dụ 'giao trễ hoàn tiền' hoặc 'đổi trả tai nghe'")
            .build();

    public static final List<Tool> ALL = List.of(GET_ORDER, GET_SHIPMENT, SEARCH_POLICY);

    private static final NumberFormat VND = NumberFormat.getInstance(Locale.forLanguageTag("vi-VN"));

    private OrderTools() {
    }

    /**
     * Thực thi tool theo tên. Lỗi do tham số (mã đơn sai...) ném IllegalArgumentException với thông điệp
     * nói rõ cách sửa, để model đọc và tự điều chỉnh.
     */
    public static String call(String name, Map<String, Object> args) {
        return switch (name) {
            case "get_order" -> getOrder(str(args, "order_id"));
            case "get_shipment" -> getShipment(str(args, "order_id"));
            case "search_policy" -> searchPolicy(str(args, "query"));
            default -> throw new IllegalArgumentException("Không có tool " + name);
        };
    }

    static String getOrder(String orderId) {
        var o = ShopNowData.order(orderId).orElseThrow(() -> new IllegalArgumentException(
                "Không tìm thấy đơn '" + orderId + "'. Mã đơn có dạng 1 chữ cái + 4 chữ số, ví dụ A1029. "
                        + "Hỏi lại khách nếu không chắc."));
        return "Đơn %s | khách: %s | sản phẩm: %s | giá trị: %sđ | trạng thái: %s | hẹn giao: %s | thanh toán: %s"
                .formatted(o.id(), o.customerName(), o.product(), VND.format(o.totalVnd()), o.status(),
                        o.promisedDate(), o.paymentMethod());
    }

    static String getShipment(String orderId) {
        var s = ShopNowData.shipment(orderId).orElseThrow(() -> new IllegalArgumentException(
                "Không có thông tin vận chuyển cho đơn '" + orderId + "'."));
        return "Đơn %s | vận chuyển: %s | quét gần nhất (%s): %s | đã giao: %s"
                .formatted(s.orderId(), s.carrier(), s.lastScanDate(), s.lastScan(),
                        s.deliveredDate().map(Object::toString).orElse("chưa"));
    }

    /** Tìm kiếm từ khoá đơn giản; bài RAG (lab05) thay bằng tìm kiếm ngữ nghĩa. */
    static String searchPolicy(String query) {
        List<String> terms = Arrays.stream(query.toLowerCase().split("\\s+")).filter(t -> t.length() > 1).toList();
        return Policies.sections().stream()
                .map(s -> Map.entry(s, score(s.heading() + " " + s.text(), terms)))
                .filter(e -> e.getValue() > 0)
                .sorted(Map.Entry.<Policies.Section, Integer>comparingByValue(Comparator.reverseOrder()))
                .limit(2)
                .map(e -> "[" + e.getKey().id() + "] " + e.getKey().heading() + ":\n" + e.getKey().text())
                .collect(Collectors.collectingAndThen(Collectors.joining("\n\n"),
                        r -> r.isEmpty() ? "Không tìm thấy mục chính sách nào khớp '" + query
                                + "'. Thử từ khoá khác, ngắn hơn." : r));
    }

    private static int score(String text, List<String> terms) {
        String t = text.toLowerCase();
        return (int) terms.stream().filter(t::contains).count();
    }

    private static String str(Map<String, Object> args, String key) {
        Object v = args.get(key);
        if (!(v instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("Thiếu tham số '" + key + "'.");
        }
        return s;
    }
}
