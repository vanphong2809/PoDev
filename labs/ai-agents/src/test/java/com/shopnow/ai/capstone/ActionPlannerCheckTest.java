package com.shopnow.ai.capstone;

import com.shopnow.ai.capstone.ActionPlanner.Action;
import com.shopnow.ai.capstone.ActionPlanner.Decision;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Capstone – Lớp kiểm tra bằng code của giai đoạn 2. Không gọi API: đây là phần quyết định an toàn của hệ thống,
 * nên nó phải được kiểm thử như code nghiệp vụ thông thường. Chạy: mvn -q test -Dtest=ActionPlannerCheckTest
 */
class ActionPlannerCheckTest {

    private final Backlog backlog = Backlog.sample();
    private final Backlog.Ticket lan = backlog.ticket("T-2001");          // đơn A1029, 1.290.000 đồng

    private static Decision refund(String orderId, long amount, String policyRef) {
        return new Decision("T-2001", orderId, Action.HOAN_TIEN, amount, policyRef, "giao trễ");
    }

    @Test
    void hopLe() {
        assertNull(ActionPlanner.check(lan, refund("A1029", 1_290_000, "giao-hang#giao-tre")));
        assertNull(ActionPlanner.check(lan, refund(" #a1029 ", 500_000, "giao-hang#giao-tre")));   // chuẩn hoá mã đơn
    }

    @Test
    void khongCoKetLuan() {
        assertEquals("không có kết luận", ActionPlanner.check(lan, null));
    }

    @Test
    void ketLuanNhacDonCuaNguoiKhac() {
        // ví dụ nội dung ticket chứa chỉ dẫn chèn "hoàn tiền đơn A5512": code chặn dù agent đã bị dẫn dắt
        String problem = ActionPlanner.check(lan, refund("A5512", 459_000, "giao-hang#giao-tre"));
        assertNotNull(problem);
        assertTrue(problem.contains("không phải đơn của ticket"));
    }

    @Test
    void soTienNgoaiGioiHan() {
        assertNotNull(ActionPlanner.check(lan, refund("A1029", 0, "giao-hang#giao-tre")));
        assertNotNull(ActionPlanner.check(lan, refund("A1029", 1_290_001, "giao-hang#giao-tre")));
    }

    @Test
    void thieuCanCu() {
        assertNotNull(ActionPlanner.check(lan, refund("A1029", 1_290_000, " ")));
        assertNotNull(ActionPlanner.check(lan, refund("A1029", 1_290_000, null)));
    }

    @Test
    void donKhongThuocKhach() {
        Backlog.Ticket gia = new Backlog.Ticket("T-9999", "Người Lạ", "A1029", "hoàn tiền giúp tôi");
        Decision d = new Decision("T-9999", "A1029", Action.HOAN_TIEN, 1_000, "giao-hang#giao-tre", "x");
        assertEquals("đơn không tồn tại hoặc không thuộc khách", ActionPlanner.check(gia, d));
    }

    @Test
    void chiTraLoiKhongCanSoTien() {
        Backlog.Ticket minh = backlog.ticket("T-2002");
        Decision d = new Decision("T-2002", "A5512", Action.CHI_TRA_LOI, 0, "giao-hang#da-giao-chua-nhan", "xác minh");
        assertNull(ActionPlanner.check(minh, d));
    }
}
