package com.interviewvault.web;

import com.interviewvault.admin.AdminService;
import com.interviewvault.common.PageResponse;
import com.interviewvault.web.dto.AdminDtos.AiSettingsRequest;
import com.interviewvault.web.dto.AdminDtos.AiSettingsView;
import com.interviewvault.web.dto.AdminDtos.AuditRow;
import com.interviewvault.web.dto.AdminDtos.ContentStatus;
import com.interviewvault.web.dto.AdminDtos.LockRequest;
import com.interviewvault.web.dto.AdminDtos.Permissions;
import com.interviewvault.web.dto.AdminDtos.ReportRow;
import com.interviewvault.web.dto.AdminDtos.ResolveRequest;
import com.interviewvault.web.dto.AdminDtos.RoleRequest;
import com.interviewvault.web.dto.AdminDtos.Stats;
import com.interviewvault.web.dto.AdminDtos.UserRow;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Khu Quản trị. Toàn bộ /api/admin/** yêu cầu Super Admin hoặc Admin (SecurityConfig);
 * việc chỉ Super Admin làm được có thêm @PreAuthorize, và quy tắc trên từng tài khoản nằm ở AdminPolicy.
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final AdminService admin;

    public AdminController(AdminService admin) {
        this.admin = admin;
    }

    @GetMapping("/permissions")
    public Permissions permissions(@AuthenticationPrincipal Jwt jwt) {
        return admin.permissions(CurrentUser.id(jwt));
    }

    @GetMapping("/stats")
    public Stats stats() {
        return admin.stats();
    }

    @GetMapping("/users")
    public PageResponse<UserRow> users(@RequestParam(required = false) String q, @RequestParam(required = false) String role,
                                       @RequestParam(required = false) Boolean locked, @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "20") int size, @AuthenticationPrincipal Jwt jwt) {
        return admin.listUsers(CurrentUser.id(jwt), q, role, locked, page, size);
    }

    @PostMapping("/users/{id}/lock")
    public UserRow lock(@PathVariable UUID id, @Valid @RequestBody LockRequest req, @AuthenticationPrincipal Jwt jwt) {
        return admin.lock(CurrentUser.id(jwt), id, req.reason());
    }

    @PostMapping("/users/{id}/unlock")
    public UserRow unlock(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return admin.unlock(CurrentUser.id(jwt), id);
    }

    @PostMapping("/users/{id}/reset-ai-quota")
    public UserRow resetAiQuota(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return admin.resetAiQuota(CurrentUser.id(jwt), id);
    }

    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @PutMapping("/users/{id}/role")
    public UserRow changeRole(@PathVariable UUID id, @Valid @RequestBody RoleRequest req, @AuthenticationPrincipal Jwt jwt) {
        return admin.changeRole(CurrentUser.id(jwt), id, req.role());
    }

    @GetMapping("/content")
    public ContentStatus content() {
        return admin.contentStatus();
    }

    /** Nạp lại nội dung từ thư mục content/ (idempotent). */
    @PostMapping("/content/reload")
    public ContentStatus reload(@AuthenticationPrincipal Jwt jwt) {
        return admin.reloadContent(CurrentUser.id(jwt));
    }

    @GetMapping("/tutor-reports")
    public PageResponse<ReportRow> reports(@RequestParam(defaultValue = "OPEN") String status,
                                           @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return admin.reports(status, page, size);
    }

    @PostMapping("/tutor-reports/{id}/resolve")
    public ResponseEntity<Void> resolve(@PathVariable UUID id, @Valid @RequestBody ResolveRequest req, @AuthenticationPrincipal Jwt jwt) {
        admin.resolveReport(CurrentUser.id(jwt), id, req.status(), req.note());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/settings/ai")
    public AiSettingsView aiSettings(@AuthenticationPrincipal Jwt jwt) {
        return admin.aiSettings(CurrentUser.id(jwt));
    }

    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @PutMapping("/settings/ai")
    public AiSettingsView updateAiSettings(@Valid @RequestBody AiSettingsRequest req, @AuthenticationPrincipal Jwt jwt) {
        return admin.updateAiSettings(CurrentUser.id(jwt), req.enabled(), req.dailyLimit());
    }

    @GetMapping("/audit")
    public PageResponse<AuditRow> audit(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size,
                                        @AuthenticationPrincipal Jwt jwt) {
        return admin.audit(CurrentUser.id(jwt), page, size);
    }
}
