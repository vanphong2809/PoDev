package com.shopnow.ai.lab03;

import com.shopnow.ai.lab03.TicketTriage.Category;
import com.shopnow.ai.lab03.TicketTriage.Priority;
import com.shopnow.ai.lab03.TicketTriage.TriageResult;

import java.util.List;

/**
 * Lab 03 – Đo prompt bằng số thay vì cảm giác: chạy bộ ticket đã gán nhãn, tính tỉ lệ đúng.
 * Mỗi lần sửa prompt, chạy lại; tỉ lệ giảm là prompt mới tệ hơn dù đọc "hay hơn".
 *
 * <p>Chạy: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab03.TriageEval
 */
public class TriageEval {

    record Case(String ticket, Category category, Priority priority) {
    }

    // Bộ mẫu nhỏ để minh hoạ; bộ thật nên có 50–200 ticket lấy từ dữ liệu thật đã ẩn thông tin cá nhân.
    static final List<Case> CASES = List.of(
            new Case("Đơn #A1029 trễ 4 ngày, huỷ và hoàn tiền giúp tôi.", Category.HOAN_TIEN, Priority.CAO),
            new Case("Bao giờ đơn #A5512 tới vậy shop?", Category.GIAO_HANG, Priority.TRUNG_BINH),
            new Case("Đổi mật khẩu ở đâu?", Category.TAI_KHOAN, Priority.THAP),
            new Case("Nồi chiên #C9001 bốc khói lần đầu dùng, nguy hiểm quá!", Category.SAN_PHAM, Priority.CAO),
            new Case("Shop có bán thẻ quà tặng không?", Category.KHAC, Priority.THAP),
            new Case("Đã trả hàng #A3300 2 tuần chưa thấy tiền về.", Category.HOAN_TIEN, Priority.CAO),
            new Case("Giày đơn #D1200 bị lệch màu so với ảnh, muốn đổi đôi khác.", Category.SAN_PHAM, Priority.TRUNG_BINH),
            new Case("Tài khoản bị trừ tiền 2 lần cho đơn #A8080.", Category.HOAN_TIEN, Priority.CAO));

    public static void main(String[] args) {
        int categoryOk = 0;
        int priorityOk = 0;
        for (Case c : CASES) {
            TriageResult r = TicketTriage.triage(c.ticket());
            boolean cat = r.category() == c.category();
            boolean pri = r.priority() == c.priority();
            categoryOk += cat ? 1 : 0;
            priorityOk += pri ? 1 : 0;
            if (!cat || !pri) {
                System.out.printf("SAI  %-55s -> %s/%s (kỳ vọng %s/%s)%n",
                        c.ticket(), r.category(), r.priority(), c.category(), c.priority());
            }
        }
        System.out.printf("Nhóm đúng: %d/%d | Ưu tiên đúng: %d/%d%n",
                categoryOk, CASES.size(), priorityOk, CASES.size());
    }
}
