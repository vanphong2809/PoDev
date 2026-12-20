package com.interviewvault.web;

import com.interviewvault.admin.RoleService;
import com.interviewvault.config.UserAccessCache;
import com.interviewvault.security.Permission;
import com.interviewvault.security.PermissionChecker;
import com.interviewvault.security.RolePermissions;
import com.interviewvault.web.dto.RoleDtos.Matrix;
import com.interviewvault.web.dto.RoleDtos.MyPermissions;
import com.interviewvault.web.dto.RoleDtos.PermissionsUpdate;
import com.interviewvault.web.dto.RoleDtos.RoleCreate;
import com.interviewvault.web.dto.RoleDtos.RoleInfo;
import com.interviewvault.web.dto.RoleDtos.RoleUpdate;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Quyền của người gọi (/api/permissions, khách cũng gọi được) và quản lý vai trò, ma trận phân quyền. */
@RestController
public class RoleController {

    private final RoleService roles;
    private final PermissionChecker perm;
    private final UserAccessCache access;

    public RoleController(RoleService roles, PermissionChecker perm, UserAccessCache access) {
        this.roles = roles;
        this.perm = perm;
        this.access = access;
    }

    /** Web dùng để dựng menu và ẩn/hiện chức năng; backend vẫn kiểm tra lại ở từng endpoint. */
    @GetMapping("/api/permissions")
    public MyPermissions mine(@AuthenticationPrincipal Jwt jwt) {
        String role = jwt == null ? RolePermissions.GUEST
            : access.get(CurrentUser.id(jwt)).map(UserAccessCache.Access::role).orElse(RolePermissions.GUEST);
        List<String> codes = perm.current().stream().map(Permission::code).toList();
        return new MyPermissions(role, roles.name(role).orElse(role), jwt != null, codes, RoleService.catalog());
    }

    @PreAuthorize("@perm.has('admin.roles.view')")
    @GetMapping("/api/admin/permission-matrix")
    public Matrix matrix(@AuthenticationPrincipal Jwt jwt) {
        return roles.matrix(CurrentUser.id(jwt));
    }

    /** Danh sách vai trò cho bộ lọc và ô chọn vai trò ở tab Người dùng. */
    @PreAuthorize("@perm.any('admin.users.view', 'admin.roles.view')")
    @GetMapping("/api/admin/roles")
    public List<RoleInfo> list(@AuthenticationPrincipal Jwt jwt) {
        return roles.roles(CurrentUser.id(jwt));
    }

    @PreAuthorize("@perm.has('admin.roles.manage')")
    @PutMapping("/api/admin/roles/{code}/permissions")
    public RoleInfo updatePermissions(@PathVariable String code, @Valid @RequestBody PermissionsUpdate req,
                                      @AuthenticationPrincipal Jwt jwt) {
        return roles.updatePermissions(CurrentUser.id(jwt), code, req.version(), req.add(), req.remove());
    }

    @PreAuthorize("@perm.has('admin.roles.manage')")
    @PostMapping("/api/admin/roles")
    public ResponseEntity<RoleInfo> create(@Valid @RequestBody RoleCreate req, @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(roles.create(CurrentUser.id(jwt), req.name(), req.description(), req.copyFrom()));
    }

    @PreAuthorize("@perm.has('admin.roles.manage')")
    @PatchMapping("/api/admin/roles/{code}")
    public RoleInfo update(@PathVariable String code, @Valid @RequestBody RoleUpdate req, @AuthenticationPrincipal Jwt jwt) {
        return roles.update(CurrentUser.id(jwt), code, req.version(), req.name(), req.description());
    }

    @PreAuthorize("@perm.has('admin.roles.manage')")
    @DeleteMapping("/api/admin/roles/{code}")
    public ResponseEntity<Void> delete(@PathVariable String code, @AuthenticationPrincipal Jwt jwt) {
        roles.delete(CurrentUser.id(jwt), code);
        return ResponseEntity.noContent().build();
    }
}
