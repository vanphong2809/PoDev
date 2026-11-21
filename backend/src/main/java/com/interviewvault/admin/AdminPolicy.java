package com.interviewvault.admin;

import com.interviewvault.domain.Role;
import java.util.UUID;

/**
 * Quy tắc phân quyền thao tác trên tài khoản (thuần, không đụng DB — xem docs/AUTH_ACCESS.md):
 * <ul>
 *   <li>Không ai tự khoá, tự đổi vai trò của chính mình.</li>
 *   <li>Super Admin khoá/mở khoá, đặt lại hạn mức AI cho mọi tài khoản khác; Admin chỉ với tài khoản Developer.</li>
 *   <li>Chỉ Super Admin gán/thu hồi Admin và Super Admin.</li>
 *   <li>Không được hạ quyền hoặc khoá Super Admin cuối cùng còn hoạt động.</li>
 * </ul>
 */
public final class AdminPolicy {

    private AdminPolicy() {}

    public static boolean canManageAccount(Role actor, UUID actorId, Role target, UUID targetId) {
        if (actorId.equals(targetId)) return false;
        return switch (actor) {
            case SUPER_ADMIN -> true;
            case ADMIN -> target == Role.DEVELOPER;
            default -> false;
        };
    }

    public static boolean canChangeRole(Role actor, UUID actorId, UUID targetId) {
        return actor == Role.SUPER_ADMIN && !actorId.equals(targetId);
    }

    /**
     * Thao tác (khoá hoặc đổi vai trò) có làm hệ thống mất Super Admin hoạt động cuối cùng không.
     * {@code activeSuperAdmins}: số Super Admin chưa bị khoá, tính cả {@code target} nếu nó là Super Admin.
     */
    public static boolean removesLastSuperAdmin(Role target, boolean targetLocked, long activeSuperAdmins) {
        return target == Role.SUPER_ADMIN && !targetLocked && activeSuperAdmins <= 1;
    }
}
