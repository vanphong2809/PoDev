package com.interviewvault.web;

import com.interviewvault.admin.AdminService;
import com.interviewvault.common.PageResponse;
import com.interviewvault.web.dto.AdminDtos.AiSettingsRequest;
import com.interviewvault.web.dto.AdminDtos.AiSettingsView;
import com.interviewvault.web.dto.AdminDtos.AuditRow;
import com.interviewvault.web.dto.AdminDtos.ContentStatus;
import com.interviewvault.web.dto.AdminDtos.LockRequest;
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
 * Khu Quản trị. Mỗi endpoint yêu cầu một mã quyền trong ma trận phân quyền (security/Permission);
 * quy tắc trên từng tài khoản (ai được thao tác với ai) nằm ở AdminPolicy.
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final AdminService admin;

    public AdminController(AdminService admin) {
        this.admin = admin;
    }

    @PreAuthorize("@perm.has('admin.overview')")
    @GetMapping("/stats")
    public Stats stats(@AuthenticationPrincipal Jwt jwt) {
        return admin.stats(CurrentUser.id(jwt));
    }

    @PreAuthorize("@perm.has('admin.users.view')")
    @GetMapping("/users")
    public PageResponse<UserRow> users(@RequestParam(required = false) String q, @RequestParam(required = false) String role,
                                       @RequestParam(required = false) Boolean locked, @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "20") int size, @AuthenticationPrincipal Jwt jwt) {
        return admin.listUsers(CurrentUser.id(jwt), q, role, locked, page, size);
    }

    @PreAuthorize("@perm.has('admin.users.lock')")
    @PostMapping("/users/{id}/lock")
    public UserRow lock(@PathVariable UUID id, @Valid @RequestBody LockRequest req, @AuthenticationPrincipal Jwt jwt) {
        return admin.lock(CurrentUser.id(jwt), id, req.reason());
    }

    @PreAuthorize("@perm.has('admin.users.lock')")
    @PostMapping("/users/{id}/unlock")
    public UserRow unlock(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return admin.unlock(CurrentUser.id(jwt), id);
    }

    @PreAuthorize("@perm.has('admin.users.quota')")
    @PostMapping("/users/{id}/reset-ai-quota")
    public UserRow resetAiQuota(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return admin.resetAiQuota(CurrentUser.id(jwt), id);
    }

    @PreAuthorize("@perm.has('admin.users.role')")
    @PutMapping("/users/{id}/role")
    public UserRow changeRole(@PathVariable UUID id, @Valid @RequestBody RoleRequest req, @AuthenticationPrincipal Jwt jwt) {
        return admin.changeRole(CurrentUser.id(jwt), id, req.role());
    }

    @PreAuthorize("@perm.has('admin.overview')")
    @GetMapping("/content")
    public ContentStatus content(@AuthenticationPrincipal Jwt jwt) {
        return admin.contentStatus(CurrentUser.id(jwt));
    }

    /** Nạp lại nội dung từ thư mục content/ (idempotent). */
    @PreAuthorize("@perm.has('admin.content.reload')")
    @PostMapping("/content/reload")
    public ContentStatus reload(@AuthenticationPrincipal Jwt jwt) {
        return admin.reloadContent(CurrentUser.id(jwt));
    }

    @PreAuthorize("@perm.has('admin.reports.resolve')")
    @GetMapping("/tutor-reports")
    public PageResponse<ReportRow> reports(@RequestParam(defaultValue = "OPEN") String status,
                                           @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
                                           @AuthenticationPrincipal Jwt jwt) {
        return admin.reports(CurrentUser.id(jwt), status, page, size);
    }

    @PreAuthorize("@perm.has('admin.reports.resolve')")
    @PostMapping("/tutor-reports/{id}/resolve")
    public ResponseEntity<Void> resolve(@PathVariable UUID id, @Valid @RequestBody ResolveRequest req, @AuthenticationPrincipal Jwt jwt) {
        admin.resolveReport(CurrentUser.id(jwt), id, req.status(), req.note());
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("@perm.has('admin.ai.view')")
    @GetMapping("/settings/ai")
    public AiSettingsView aiSettings(@AuthenticationPrincipal Jwt jwt) {
        return admin.aiSettings(CurrentUser.id(jwt));
    }

    @PreAuthorize("@perm.has('admin.ai.edit')")
    @PutMapping("/settings/ai")
    public AiSettingsView updateAiSettings(@Valid @RequestBody AiSettingsRequest req, @AuthenticationPrincipal Jwt jwt) {
        return admin.updateAiSettings(CurrentUser.id(jwt), req.enabled(), req.dailyLimit());
    }

    @PreAuthorize("@perm.any('admin.audit.own', 'admin.audit.all')")
    @GetMapping("/audit")
    public PageResponse<AuditRow> audit(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size,
                                        @AuthenticationPrincipal Jwt jwt) {
        return admin.audit(CurrentUser.id(jwt), page, size);
    }
}
