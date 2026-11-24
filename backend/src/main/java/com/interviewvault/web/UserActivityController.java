package com.interviewvault.web;

import com.interviewvault.activity.UserActivityService;
import com.interviewvault.admin.AdminService;
import com.interviewvault.common.PageResponse;
import com.interviewvault.security.PermissionChecker;
import com.interviewvault.web.dto.ActivityDtos.ActivityItem;
import com.interviewvault.web.dto.ActivityDtos.UserDetail;
import com.interviewvault.web.dto.ActivityDtos.UserOverview;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Trang Hoạt động của một người dùng trong khu Quản trị (docs/USER_ACTIVITY_PLAN.md). Chỉ đọc. */
@RestController
@RequestMapping("/api/admin/users/{id}")
public class UserActivityController {

    private final AdminService admin;
    private final UserActivityService activity;
    private final PermissionChecker perm;

    public UserActivityController(AdminService admin, UserActivityService activity, PermissionChecker perm) {
        this.admin = admin;
        this.activity = activity;
        this.perm = perm;
    }

    @PreAuthorize("@perm.has('admin.users.view')")
    @GetMapping
    public UserDetail detail(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        UUID me = CurrentUser.id(jwt);
        return admin.detail(me, id, perm.has("admin.users.activity") && activity.canView(me, id));
    }

    @PreAuthorize("@perm.has('admin.users.activity')")
    @GetMapping("/overview")
    public UserOverview overview(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return activity.overview(CurrentUser.id(jwt), id);
    }

    /** `type`: REVIEW | ARTICLE | EXAM | MOCK | TUTOR | QUIZ | LOGIN, bỏ trống = tất cả. 90 ngày gần nhất. */
    @PreAuthorize("@perm.has('admin.users.activity')")
    @GetMapping("/activity")
    public PageResponse<ActivityItem> activity(@PathVariable UUID id, @RequestParam(required = false) String type,
                                               @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
                                               @AuthenticationPrincipal Jwt jwt) {
        return activity.activity(CurrentUser.id(jwt), id, type, page, size);
    }
}
