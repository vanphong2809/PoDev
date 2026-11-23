package com.interviewvault.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** DTO ma trận phân quyền (docs/PERMISSION_MATRIX_PLAN.md). */
public final class RoleDtos {

    private RoleDtos() {}

    public record PermissionInfo(String code, String label, boolean sensitive, boolean guestAllowed) {}

    /** Nhóm chức năng = mục menu. */
    public record GroupInfo(String code, String label, String menuPath, List<PermissionInfo> permissions) {}

    /**
     * `editable`: có sửa được quyền của vai trò này không (Super Admin luôn đủ quyền, không sửa).
     * `system`: vai trò có sẵn, không đổi tên hay xoá được.
     */
    public record RoleInfo(String code, String name, String description, boolean system, boolean editable,
                           int version, long userCount, List<String> permissions) {}

    public record Matrix(List<GroupInfo> groups, List<RoleInfo> roles) {}

    /** Chỉ gửi phần thay đổi; `version` là version của vai trò lúc tải ma trận (khác thì 409). */
    public record PermissionsUpdate(@NotNull Integer version,
                                    @Size(max = 100) List<String> add,
                                    @Size(max = 100) List<String> remove) {}

    public record RoleCreate(@NotBlank(message = "Hãy nhập tên vai trò") @Size(max = 60) String name,
                             @Size(max = 300) String description,
                             String copyFrom) {}

    public record RoleUpdate(@NotNull Integer version,
                             @NotBlank(message = "Hãy nhập tên vai trò") @Size(max = 60) String name,
                             @Size(max = 300) String description) {}

    /** Quyền của người gọi (khách: vai trò GUEST) và danh mục nhóm để web dựng menu. */
    public record MyPermissions(String role, String roleName, boolean signedIn, List<String> permissions,
                                List<GroupInfo> groups) {}
}
