package com.interviewvault.security;

import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Danh mục chức năng (quyền) do code định nghĩa. Mỗi mã gắn với điểm kiểm tra trong controller
 * ({@code @PreAuthorize("@perm.has('mã')")}); giao diện Phân quyền chỉ bật/tắt mã cho từng vai trò, không tạo mã mới.
 * Thêm mã mới: thêm vào đây, gắn vào endpoint, và seed quyền mặc định bằng một migration Flyway.
 */
public enum Permission {
    DASHBOARD_VIEW("dashboard.view", PermissionGroup.DASHBOARD, "Xem trang chủ cá nhân", false, false),
    DASHBOARD_GOAL("dashboard.goal", PermissionGroup.DASHBOARD, "Đặt mục tiêu, ghi thời gian học", false, false),

    ARTICLES_READ("articles.read", PermissionGroup.ARTICLES, "Xem danh sách, đọc bài, tìm kiếm", false, true),
    ARTICLES_TRACK("articles.track", PermissionGroup.ARTICLES, "Đánh dấu đã đọc, lưu tiến độ đọc", false, false),
    ARTICLES_SAVE("articles.save", PermissionGroup.ARTICLES, "Lưu bài viết", false, false),
    ARTICLES_AI_CHAT("articles.ai.chat", PermissionGroup.ARTICLES, "Hỏi đáp AI theo bài đang đọc", false, false),

    QUESTIONS_VIEW("questions.view", PermissionGroup.QUESTIONS, "Xem danh sách và nội dung câu hỏi", false, false),
    QUESTIONS_ANSWER("questions.answer", PermissionGroup.QUESTIONS, "Xem đáp án mẫu", false, false),
    QUESTIONS_SAVE("questions.save", PermissionGroup.QUESTIONS, "Lưu câu hỏi", false, false),

    QUIZ_TAKE("quiz.take", PermissionGroup.QUIZ, "Làm trắc nghiệm", false, true),

    EXAMS_VIEW("exams.view", PermissionGroup.EXAMS, "Xem đề và lịch sử làm bài", false, false),
    EXAMS_TAKE("exams.take", PermissionGroup.EXAMS, "Làm và nộp bài thi", false, false),

    MOCK_RUN("mock.run", PermissionGroup.MOCK, "Tạo, làm, xem kết quả phỏng vấn thử", false, false),

    TUTOR_CHAT("tutor.chat", PermissionGroup.TUTOR, "Trò chuyện với AI", false, false),
    TUTOR_REPORT("tutor.report", PermissionGroup.TUTOR, "Báo cáo câu hỏi AI sai", false, false),

    REVIEW_RUN("review.run", PermissionGroup.REVIEW, "Ôn thẻ, tự đánh giá mức nắm (SRS)", false, false),

    PROGRESS_VIEW("progress.view", PermissionGroup.PROGRESS, "Xem tiến độ học", false, false),

    SAVED_VIEW("saved.view", PermissionGroup.SAVED, "Xem mục đã lưu", false, false),

    ADMIN_OVERVIEW("admin.overview", PermissionGroup.ADMIN, "Xem tổng quan, thống kê, trạng thái nội dung", false, false),
    ADMIN_CONTENT_RELOAD("admin.content.reload", PermissionGroup.ADMIN, "Nạp lại nội dung", false, false),
    ADMIN_USERS_VIEW("admin.users.view", PermissionGroup.ADMIN, "Xem danh sách người dùng", false, false),
    ADMIN_USERS_ACTIVITY("admin.users.activity", PermissionGroup.ADMIN, "Xem hoạt động học của người dùng", false, false),
    ADMIN_USERS_LOCK("admin.users.lock", PermissionGroup.ADMIN, "Khoá và mở khoá tài khoản", true, false),
    ADMIN_USERS_QUOTA("admin.users.quota", PermissionGroup.ADMIN, "Đặt lại lượt AI trong ngày", false, false),
    ADMIN_USERS_ROLE("admin.users.role", PermissionGroup.ADMIN, "Gán vai trò cho người dùng", true, false),
    ADMIN_REPORTS_RESOLVE("admin.reports.resolve", PermissionGroup.ADMIN, "Xem và xử lý báo cáo câu hỏi AI", false, false),
    ADMIN_AI_VIEW("admin.ai.view", PermissionGroup.ADMIN, "Xem cài đặt AI", false, false),
    ADMIN_AI_EDIT("admin.ai.edit", PermissionGroup.ADMIN, "Sửa cài đặt AI", true, false),
    ADMIN_AUDIT_OWN("admin.audit.own", PermissionGroup.ADMIN, "Xem nhật ký của chính mình", false, false),
    ADMIN_AUDIT_ALL("admin.audit.all", PermissionGroup.ADMIN, "Xem nhật ký của mọi người", false, false),
    ADMIN_ROLES_VIEW("admin.roles.view", PermissionGroup.ADMIN, "Xem ma trận phân quyền", false, false),
    ADMIN_ROLES_MANAGE("admin.roles.manage", PermissionGroup.ADMIN, "Sửa ma trận, thêm/sửa/xoá vai trò", true, false);

    private static final Map<String, Permission> BY_CODE =
        Arrays.stream(values()).collect(Collectors.toUnmodifiableMap(Permission::code, Function.identity()));

    private final String code;
    private final PermissionGroup group;
    private final String label;
    private final boolean sensitive;
    private final boolean guestAllowed;

    Permission(String code, PermissionGroup group, String label, boolean sensitive, boolean guestAllowed) {
        this.code = code;
        this.group = group;
        this.label = label;
        this.sensitive = sensitive;
        this.guestAllowed = guestAllowed;
    }

    public String code() { return code; }

    public PermissionGroup group() { return group; }

    public String label() { return label; }

    /** Quyền nhạy cảm: ai có thì thao tác được với tài khoản/cấu hình của người khác (xem AdminPolicy). */
    public boolean sensitive() { return sensitive; }

    /** Khách (chưa đăng nhập) chỉ được bật các quyền này; quyền khác cần đăng nhập. */
    public boolean guestAllowed() { return guestAllowed; }

    public static Optional<Permission> of(String code) {
        return Optional.ofNullable(code == null ? null : BY_CODE.get(code));
    }
}
