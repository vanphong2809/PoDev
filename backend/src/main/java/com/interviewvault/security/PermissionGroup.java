package com.interviewvault.security;

/**
 * Nhóm chức năng = một mục trên menu (docs/PERMISSION_MATRIX_PLAN.md). Một vai trò "vào được" nhóm khi có
 * ít nhất một {@link Permission} trong nhóm; không lưu quyền nhóm riêng.
 */
public enum PermissionGroup {
    DASHBOARD("Trang chủ", "/"),
    ARTICLES("Bài viết chuyên sâu", "/articles"),
    QUESTIONS("Bộ câu hỏi phỏng vấn", "/questions"),
    QUIZ("Trắc nghiệm theo chủ đề", "/quiz"),
    EXAMS("Đề thi tổng hợp", "/exams"),
    MOCK("Phỏng vấn thử", "/mock"),
    TUTOR("Luyện tự luận với AI", "/tutor"),
    REVIEW("Ôn thẻ đến hạn", "/review"),
    PROGRESS("Tiến độ", "/progress"),
    SAVED("Đã lưu", "/saved"),
    ADMIN("Quản trị hệ thống", "/admin");

    private final String label;
    private final String menuPath;

    PermissionGroup(String label, String menuPath) {
        this.label = label;
        this.menuPath = menuPath;
    }

    public String label() { return label; }

    public String menuPath() { return menuPath; }
}
