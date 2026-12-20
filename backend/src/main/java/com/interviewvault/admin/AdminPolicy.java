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
 *   <li>Hệ thống chỉ có <b>một</b> Super Admin (tài khoản ADMIN_EMAIL): không ai gán được vai trò Super Admin,
 *       và vai trò của Super Admin không đổi được. Database chặn thêm bằng unique index (V9).</li>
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

    /**
     * Có được gán vai trò {@code newRole} (có các quyền {@code newRolePerms}) cho người khác không.
     * Không ai gán được Super Admin (kể cả Super Admin) và Khách.
     */
    public static boolean canAssignRole(String actorRole, Set<Permission> actorPerms, String newRole, Set<Permission> newRolePerms) {
        if (RolePermissions.GUEST.equals(newRole) || isSuperAdmin(newRole)) return false;
        if (isSuperAdmin(actorRole)) return true;
        return coversSensitive(actorPerms, newRolePerms);
    }

    /**
     * Có được xem hoạt động học của {@code target} không (docs/USER_ACTIVITY_PLAN.md Q2): không ai xem được Super Admin
     * qua trang này; Super Admin xem được mọi người khác; người khác xem được tài khoản không có quyền nhạy cảm nào
     * mà mình không có (kể cả chính mình).
     */
    public static boolean canViewActivity(String actorRole, Set<Permission> actorPerms, UUID actorId,
                                          String targetRole, Set<Permission> targetPerms, UUID targetId) {
        if (isSuperAdmin(targetRole)) return false;
        if (isSuperAdmin(actorRole)) return true;
        return coversSensitive(actorPerms, targetPerms);
    }

    /**
     * Có được nhìn thấy tài khoản, vai trò hoặc dấu vết của {@code targetRole} hay không.
     * Super Admin ẩn danh hoàn toàn với mọi vai trò khác.
     */
    public static boolean canSeeRole(String actorRole, String targetRole) {
        return !isSuperAdmin(targetRole) || isSuperAdmin(actorRole);
    }

    /**
     * Có được xem dòng nhật ký quản trị do {@code entryActorRole} thực hiện hay không.
     * Kể cả khi vai trò khác được bật quyền {@code admin.audit.all}, chỉ Super Admin mới xem được thao tác của Super Admin.
     */
    public static boolean canViewAuditOf(String actorRole, String entryActorRole) {
        return canSeeRole(actorRole, entryActorRole);
    }

    /**
     * Có được xem thông tin hoạt động tóm tắt (đăng nhập gần nhất, lượt AI hôm nay) của {@code targetRole}
     * trong danh sách người dùng hay không: chỉ Super Admin thấy thông tin hoạt động của chính Super Admin.
     */
    public static boolean canViewActivitySummary(String actorRole, String targetRole) {
        return canSeeRole(actorRole, targetRole);
    }

    /** Vai trò của người đang là Super Admin không đổi được: hệ thống luôn giữ đúng một Super Admin. */
    public static boolean canChangeRoleOf(String targetRole) {
        return !isSuperAdmin(targetRole);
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
