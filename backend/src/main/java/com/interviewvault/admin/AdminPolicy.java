package com.interviewvault.admin;

import com.interviewvault.security.Permission;
import com.interviewvault.security.RolePermissions;
import java.util.Set;
import java.util.UUID;

/**
 * Quy tắc "ai được thao tác với ai" (thuần, không đụng DB — xem docs/AUTH_ACCESS.md). Ma trận phân quyền quyết định
 * người dùng được làm việc gì; lớp này quyết định được làm việc đó với tài khoản nào:
 * <ul>
 *   <li>Không ai tự khoá, tự đổi vai trò của chính mình.</li>
 *   <li>Chỉ Super Admin thao tác được với Super Admin khác và gán vai trò Super Admin.</li>
 *   <li>Người khác chỉ thao tác được với tài khoản (hoặc gán vai trò) không có quyền nhạy cảm nào mà mình không có,
 *       để không ai dùng quyền thấp hơn tác động lên người quyền cao hơn.</li>
 *   <li>Không được hạ quyền hoặc khoá Super Admin cuối cùng còn hoạt động.</li>
 * </ul>
 */
public final class AdminPolicy {

    private AdminPolicy() {}

    public static boolean canManageAccount(String actorRole, Set<Permission> actorPerms, UUID actorId,
                                           String targetRole, Set<Permission> targetPerms, UUID targetId) {
        if (actorId.equals(targetId)) return false;
        if (isSuperAdmin(actorRole)) return true;
        if (isSuperAdmin(targetRole)) return false;
        return coversSensitive(actorPerms, targetPerms);
    }

    /** Có được gán vai trò {@code newRole} (có các quyền {@code newRolePerms}) cho người khác không. */
    public static boolean canAssignRole(String actorRole, Set<Permission> actorPerms, String newRole, Set<Permission> newRolePerms) {
        if (RolePermissions.GUEST.equals(newRole)) return false;
        if (isSuperAdmin(actorRole)) return true;
        if (isSuperAdmin(newRole)) return false;
        return coversSensitive(actorPerms, newRolePerms);
    }

    /**
     * Thao tác (khoá hoặc đổi vai trò) có làm hệ thống mất Super Admin hoạt động cuối cùng không.
     * {@code activeSuperAdmins}: số Super Admin chưa bị khoá, tính cả {@code target} nếu nó là Super Admin.
     */
    public static boolean removesLastSuperAdmin(String targetRole, boolean targetLocked, long activeSuperAdmins) {
        return isSuperAdmin(targetRole) && !targetLocked && activeSuperAdmins <= 1;
    }

    /** Mọi quyền nhạy cảm của {@code other} đều nằm trong {@code mine}. */
    static boolean coversSensitive(Set<Permission> mine, Set<Permission> other) {
        for (Permission p : other) if (p.sensitive() && !mine.contains(p)) return false;
        return true;
    }

    private static boolean isSuperAdmin(String role) {
        return RolePermissions.SUPER_ADMIN.equals(role);
    }
}
