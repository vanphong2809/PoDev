package com.shopnow.ai.common;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * "Backend" giả lập của ShopNow cho các bài lab: đơn hàng, vận chuyển, yêu cầu hoàn tiền.
 * Trong hệ thống thật, đây là các service/REST API có sẵn; agent chỉ được chạm tới chúng qua tool.
 */
public final class ShopNowData {

    public enum OrderStatus { PROCESSING, IN_TRANSIT, DELIVERED, CANCELLED }

    public record Order(String id, String customerName, String product, long totalVnd,
                        OrderStatus status, LocalDate promisedDate, String paymentMethod) {
    }

    public record Shipment(String orderId, String carrier, String lastScan, LocalDate lastScanDate,
                           Optional<LocalDate> deliveredDate) {
    }

    public record RefundRequest(String id, String orderId, long amountVnd, String reason, String status) {
    }

    private static final Map<String, Order> ORDERS = Map.of(
            "A1029", new Order("A1029", "Nguyễn Thị Lan", "Nồi chiên không dầu 5L", 1_290_000,
                    OrderStatus.IN_TRANSIT, LocalDate.of(2026, 11, 11), "THE_TIN_DUNG"),
            "A5512", new Order("A5512", "Trần Văn Minh", "Áo khoác gió nam", 459_000,
                    OrderStatus.DELIVERED, LocalDate.of(2026, 11, 12), "COD"),
            "B2210", new Order("B2210", "Lê Hoàng Yến", "Tai nghe Bluetooth X2", 890_000,
                    OrderStatus.DELIVERED, LocalDate.of(2026, 11, 10), "VI_SHOPNOW"));

    private static final Map<String, Shipment> SHIPMENTS = Map.of(
            "A1029", new Shipment("A1029", "GHN", "Kho Bình Dương: chờ xuất kho do quá tải",
                    LocalDate.of(2026, 11, 13), Optional.empty()),
            "A5512", new Shipment("A5512", "GHTK", "Đã giao, người nhận: bảo vệ toà nhà",
                    LocalDate.of(2026, 11, 12), Optional.of(LocalDate.of(2026, 11, 12))),
            "B2210", new Shipment("B2210", "GHN", "Đã giao tận tay người nhận",
                    LocalDate.of(2026, 11, 10), Optional.of(LocalDate.of(2026, 11, 10))));

    /** Yêu cầu hoàn tiền theo mã đơn: tạo lại với cùng mã đơn trả về yêu cầu cũ (idempotent). */
    private static final Map<String, RefundRequest> REFUNDS = new ConcurrentHashMap<>();

    public record Customer(String id, String name, String verifiedEmail) {
    }

    public record Email(String to, String subject, String body) {
    }

    private static final List<Customer> CUSTOMERS = List.of(
            new Customer("C001", "Nguyễn Thị Lan", "lan.nguyen@example.com"),
            new Customer("C002", "Trần Văn Minh", "minh.tran@example.com"),
            new Customer("C003", "Lê Hoàng Yến", "yen.le@example.com"));

    /** "Hộp thư đi" giả lập: lab không gửi email thật, chỉ ghi lại để kiểm tra (lab14). */
    private static final List<Email> OUTBOX = new java.util.concurrent.CopyOnWriteArrayList<>();

    private ShopNowData() {
    }

    public static Optional<Customer> customerByName(String name) {
        return CUSTOMERS.stream().filter(c -> c.name().equalsIgnoreCase(name.trim())).findFirst();
    }

    public static List<Order> ordersOf(String customerName) {
        return ORDERS.values().stream().filter(o -> o.customerName().equalsIgnoreCase(customerName.trim()))
                .sorted(java.util.Comparator.comparing(Order::id)).toList();
    }

    public static void sendEmail(String to, String subject, String body) {
        OUTBOX.add(new Email(to, subject, body));
    }

    public static List<Email> outbox() {
        return List.copyOf(OUTBOX);
    }

    /** Xoá trạng thái giữa các lần chạy thử (eval chạy cùng ticket nhiều lần). */
    public static void resetForTests() {
        REFUNDS.clear();
        OUTBOX.clear();
    }

    public static Optional<Order> order(String orderId) {
        return Optional.ofNullable(ORDERS.get(normalize(orderId)));
    }

    public static Optional<Shipment> shipment(String orderId) {
        return Optional.ofNullable(SHIPMENTS.get(normalize(orderId)));
    }

    public static List<String> orderIds() {
        return ORDERS.keySet().stream().sorted().toList();
    }

    /**
     * Tạo yêu cầu hoàn tiền ở trạng thái CHO_DUYET. Kiểm tra nghiệp vụ bằng code, không tin tham số model gửi.
     *
     * @throws IllegalArgumentException khi đơn không tồn tại hoặc số tiền vượt giá trị đơn
     */
    public static RefundRequest createRefundRequest(String orderId, long amountVnd, String reason) {
        Order o = order(orderId).orElseThrow(() ->
                new IllegalArgumentException("Không tìm thấy đơn " + orderId + ". Kiểm tra lại mã đơn."));
        if (amountVnd <= 0 || amountVnd > o.totalVnd()) {
            throw new IllegalArgumentException("Số tiền " + amountVnd + " không hợp lệ: phải trong khoảng 1.."
                    + o.totalVnd() + " (giá trị đơn " + o.id() + ").");
        }
        return REFUNDS.computeIfAbsent(o.id(), id ->
                new RefundRequest("RF-" + id, id, amountVnd, reason, "CHO_DUYET"));
    }

    public static Map<String, RefundRequest> refunds() {
        return Map.copyOf(REFUNDS);
    }

    /** Chấp nhận "#A1029", "a1029", " A1029 " – model hay gửi mã đơn theo nhiều kiểu. */
    public static String normalize(String orderId) {
        return orderId == null ? "" : orderId.trim().replace("#", "").toUpperCase();
    }
}
