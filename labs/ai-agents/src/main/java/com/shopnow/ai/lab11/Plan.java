package com.shopnow.ai.lab11;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.shopnow.ai.lab10.Specialists.Role;

import java.util.List;

/**
 * Lab 11 – Kế hoạch là DỮ LIỆU, không phải đoạn văn: một danh sách task có phụ thuộc (DAG), mỗi task giao cho một vai trò,
 * có tiêu chí kiểm chứng. Nhờ vậy code kiểm tra được kế hoạch, người duyệt được, lưu lại và chạy tiếp được.
 */
public record Plan(
        @JsonPropertyDescription("Mục tiêu tổng, nhắc lại ngắn gọn") String goal,
        @JsonPropertyDescription("Từ 2 đến 10 task") List<PlanTask> tasks) {

    public record PlanTask(
            @JsonPropertyDescription("Mã ngắn duy nhất: t1, t2, ...") String id,
            @JsonPropertyDescription("Tên việc, tối đa 12 từ") String title,
            @JsonPropertyDescription("Vai trò thực hiện") Role role,
            @JsonPropertyDescription("Chỉ dẫn đủ để làm độc lập: dùng dữ liệu nào, ra kết quả gì") String instructions,
            @JsonPropertyDescription("Mã các task phải xong trước; rỗng nếu làm ngay được") List<String> dependsOn,
            @JsonPropertyDescription("Tiêu chí kiểm chứng kết quả: cụ thể, kiểm tra được") String acceptanceCriteria) {

        /** Chính sách trong CODE, không để planner quyết: việc có tác dụng phụ luôn cần người duyệt. */
        public boolean requiresApproval() {
            return role == Role.REFUND_OPS;
        }
    }

    public PlanTask task(String id) {
        return tasks.stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
    }

    public String render() {
        StringBuilder sb = new StringBuilder("Kế hoạch: " + goal + "\n");
        for (PlanTask t : tasks) {
            sb.append(String.format("  %-4s %-16s %-55s sau %s%s%n", t.id(), t.role(), t.title(), t.dependsOn(),
                    t.requiresApproval() ? "  [CẦN DUYỆT]" : ""));
        }
        return sb.toString();
    }
}
