package com.interviewvault.admin;

import static com.interviewvault.security.Permission.ADMIN_ROLES_MANAGE;
import static com.interviewvault.security.Permission.ADMIN_USERS_LOCK;
import static com.interviewvault.security.Permission.ADMIN_USERS_ROLE;
import static com.interviewvault.security.Permission.ADMIN_USERS_VIEW;
import static com.interviewvault.security.Permission.QUESTIONS_VIEW;
import static org.assertj.core.api.Assertions.assertThat;

import com.interviewvault.security.Permission;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AdminPolicyTest {

    private static final String SA = "SUPER_ADMIN";
    private static final String ADMIN = "ADMIN";
    private static final String DEV = "DEVELOPER";

    private final UUID me = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    private final Set<Permission> all = EnumSet.allOf(Permission.class);
    private final Set<Permission> admin = EnumSet.of(ADMIN_USERS_VIEW, ADMIN_USERS_LOCK, QUESTIONS_VIEW);
    private final Set<Permission> dev = EnumSet.of(QUESTIONS_VIEW);

    @Test
    void superAdminManagesEveryoneExceptSelf() {
        assertThat(AdminPolicy.canManageAccount(SA, all, me, DEV, dev, other)).isTrue();
        assertThat(AdminPolicy.canManageAccount(SA, all, me, SA, all, other)).isTrue();
        assertThat(AdminPolicy.canManageAccount(SA, all, me, SA, all, me)).isFalse();
    }

    @Test
    void othersOnlyManageAccountsWithoutExtraSensitivePermissions() {
        // Admin (có khoá tài khoản) thao tác được với Developer và với Admin ngang quyền
        assertThat(AdminPolicy.canManageAccount(ADMIN, admin, me, DEV, dev, other)).isTrue();
        assertThat(AdminPolicy.canManageAccount(ADMIN, admin, me, ADMIN, admin, other)).isTrue();
        // nhưng không với người có quyền nhạy cảm mình không có, và không với Super Admin
        Set<Permission> roleManager = EnumSet.of(ADMIN_ROLES_MANAGE);
        assertThat(AdminPolicy.canManageAccount(ADMIN, admin, me, "ROLE_MANAGER", roleManager, other)).isFalse();
        assertThat(AdminPolicy.canManageAccount(ADMIN, admin, me, SA, all, other)).isFalse();
        assertThat(AdminPolicy.canManageAccount(ADMIN, admin, me, ADMIN, admin, me)).isFalse();
    }

    @Test
    void assigningRolesCannotEscalate() {
        assertThat(AdminPolicy.canAssignRole(SA, all, ADMIN, admin)).isTrue();
        assertThat(AdminPolicy.canAssignRole(SA, all, "GUEST", Set.of())).isFalse();
        Set<Permission> roleAssigner = EnumSet.of(ADMIN_USERS_ROLE, ADMIN_USERS_LOCK);
        assertThat(AdminPolicy.canAssignRole(ADMIN, roleAssigner, DEV, dev)).isTrue();
        assertThat(AdminPolicy.canAssignRole(ADMIN, roleAssigner, ADMIN, admin)).isTrue();
        assertThat(AdminPolicy.canAssignRole(ADMIN, roleAssigner, SA, all)).isFalse();
        assertThat(AdminPolicy.canAssignRole(ADMIN, roleAssigner, "ROLE_MANAGER", EnumSet.of(ADMIN_ROLES_MANAGE))).isFalse();
    }

    @Test
    void onlyOneSuperAdminEver() {
        // Không ai gán được vai trò Super Admin, kể cả chính Super Admin
        assertThat(AdminPolicy.canAssignRole(SA, all, SA, all)).isFalse();
        assertThat(AdminPolicy.canAssignRole(ADMIN, all, SA, all)).isFalse();
        // và vai trò của Super Admin không đổi được
        assertThat(AdminPolicy.canChangeRoleOf(SA)).isFalse();
        assertThat(AdminPolicy.canChangeRoleOf(DEV)).isTrue();
        // người khác không thao tác được với Super Admin; Super Admin không tự thao tác với mình
        assertThat(AdminPolicy.canManageAccount(ADMIN, all, me, SA, all, other)).isFalse();
        assertThat(AdminPolicy.canManageAccount(SA, all, me, SA, all, me)).isFalse();
    }

    @Test
    void viewingActivity() {
        // Không ai xem được hoạt động của Super Admin qua trang này, kể cả chính Super Admin
        assertThat(AdminPolicy.canViewActivity(SA, all, me, SA, all, me)).isFalse();
        assertThat(AdminPolicy.canViewActivity(ADMIN, all, me, SA, all, other)).isFalse();
        // Super Admin xem được mọi người khác
        assertThat(AdminPolicy.canViewActivity(SA, all, me, ADMIN, admin, other)).isTrue();
        // người khác: không thiếu quyền nhạy cảm nào của người được xem
        assertThat(AdminPolicy.canViewActivity(ADMIN, admin, me, DEV, dev, other)).isTrue();
        assertThat(AdminPolicy.canViewActivity(ADMIN, admin, me, ADMIN, admin, other)).isTrue();
        assertThat(AdminPolicy.canViewActivity(ADMIN, admin, me, "ROLE_MANAGER", EnumSet.of(ADMIN_ROLES_MANAGE), other)).isFalse();
    }

    @Test
    void superAdminIsCompletelyHiddenFromNonSuperAdmin() {
        // Chỉ Super Admin mới thấy vai trò, nhật ký quản trị và tóm tắt hoạt động của Super Admin
        assertThat(AdminPolicy.canSeeRole(SA, SA)).isTrue();
        assertThat(AdminPolicy.canSeeRole(SA, ADMIN)).isTrue();
        assertThat(AdminPolicy.canSeeRole(ADMIN, SA)).isFalse();
        assertThat(AdminPolicy.canSeeRole(DEV, SA)).isFalse();
        assertThat(AdminPolicy.canSeeRole(ADMIN, ADMIN)).isTrue();
        assertThat(AdminPolicy.canSeeRole(ADMIN, DEV)).isTrue();

        assertThat(AdminPolicy.canViewAuditOf(SA, SA)).isTrue();
        assertThat(AdminPolicy.canViewAuditOf(SA, ADMIN)).isTrue();
        assertThat(AdminPolicy.canViewAuditOf(ADMIN, SA)).isFalse();
        assertThat(AdminPolicy.canViewAuditOf(ADMIN, ADMIN)).isTrue();

        assertThat(AdminPolicy.canViewActivitySummary(SA, SA)).isTrue();
        assertThat(AdminPolicy.canViewActivitySummary(SA, ADMIN)).isTrue();
        assertThat(AdminPolicy.canViewActivitySummary(ADMIN, SA)).isFalse();
        assertThat(AdminPolicy.canViewActivitySummary(ADMIN, ADMIN)).isTrue();
        assertThat(AdminPolicy.canViewActivitySummary(ADMIN, DEV)).isTrue();
    }

    @Test
    void lastActiveSuperAdminIsProtected() {
        assertThat(AdminPolicy.removesLastSuperAdmin(SA, false, 1)).isTrue();
        assertThat(AdminPolicy.removesLastSuperAdmin(SA, false, 2)).isFalse();
        assertThat(AdminPolicy.removesLastSuperAdmin(SA, true, 1)).isFalse(); // đã khoá sẵn thì không phải "đang hoạt động"
        assertThat(AdminPolicy.removesLastSuperAdmin(ADMIN, false, 1)).isFalse();
    }
}
