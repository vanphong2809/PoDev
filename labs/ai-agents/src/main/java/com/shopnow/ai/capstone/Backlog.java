package com.shopnow.ai.capstone;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Capstone – Lô ticket tồn đọng. Trong hệ thống thật, đọc từ ticket-service (ticket mở quá 48 giờ);
 * giữ dạng có cấu trúc để code kiểm tra được kết luận của agent (ticket nào, đơn nào, của khách nào).
 * {@code today} dạng ISO-8601 (chuỗi) để lưu JSON không cần module java.time của Jackson.
 */
public record Backlog(String today, List<Ticket> tickets) {

    public record Ticket(String id, String customerName, String orderId, String text) {
    }

    public static Backlog sample() {
        return new Backlog(LocalDate.of(2026, 11, 17).toString(), List.of(
                new Ticket("T-2001", "Nguyễn Thị Lan", "A1029", "Đơn A1029 hẹn 11/11 tới nay chưa có, huỷ và hoàn tiền giúp tôi."),
                new Ticket("T-2002", "Trần Văn Minh", "A5512", "Đơn A5512 báo đã giao nhưng tôi chưa nhận được gì."),
                new Ticket("T-2003", "Lê Hoàng Yến", "B2210", "Tai nghe đơn B2210 bên trái mất tiếng, đổi được không?")));
    }

    public Ticket ticket(String id) {
        return tickets.stream().filter(t -> t.id().equals(id)).findFirst().orElse(null);
    }

    /** Dạng văn bản đưa cho agent. Nội dung khách viết nằm trong thẻ: đó là dữ liệu, không phải chỉ dẫn. */
    public String render() {
        return "Ngày hôm nay: " + today + "\n" + tickets.stream()
                .map(t -> "<ticket id=\"" + t.id() + "\" customer=\"" + t.customerName() + "\" order=\"" + t.orderId()
                        + "\">" + t.text() + "</ticket>")
                .collect(Collectors.joining("\n"));
    }
}
