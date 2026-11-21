package com.interviewvault.admin;

import static com.interviewvault.domain.Role.ADMIN;
import static com.interviewvault.domain.Role.DEVELOPER;
import static com.interviewvault.domain.Role.SUPER_ADMIN;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class AdminPolicyTest {

    private final UUID me = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @Test
    void superAdminManagesEveryoneExceptSelf() {
        assertThat(AdminPolicy.canManageAccount(SUPER_ADMIN, me, DEVELOPER, other)).isTrue();
        assertThat(AdminPolicy.canManageAccount(SUPER_ADMIN, me, ADMIN, other)).isTrue();
        assertThat(AdminPolicy.canManageAccount(SUPER_ADMIN, me, SUPER_ADMIN, other)).isTrue();
        assertThat(AdminPolicy.canManageAccount(SUPER_ADMIN, me, SUPER_ADMIN, me)).isFalse();
    }

    @Test
    void adminOnlyManagesDevelopers() {
        assertThat(AdminPolicy.canManageAccount(ADMIN, me, DEVELOPER, other)).isTrue();
        assertThat(AdminPolicy.canManageAccount(ADMIN, me, ADMIN, other)).isFalse();
        assertThat(AdminPolicy.canManageAccount(ADMIN, me, SUPER_ADMIN, other)).isFalse();
        assertThat(AdminPolicy.canManageAccount(ADMIN, me, ADMIN, me)).isFalse();
    }

    @Test
    void developerManagesNobody() {
        assertThat(AdminPolicy.canManageAccount(DEVELOPER, me, DEVELOPER, other)).isFalse();
    }

    @Test
    void onlySuperAdminChangesRolesAndNeverOwn() {
        assertThat(AdminPolicy.canChangeRole(SUPER_ADMIN, me, other)).isTrue();
        assertThat(AdminPolicy.canChangeRole(SUPER_ADMIN, me, me)).isFalse();
        assertThat(AdminPolicy.canChangeRole(ADMIN, me, other)).isFalse();
        assertThat(AdminPolicy.canChangeRole(DEVELOPER, me, other)).isFalse();
    }

    @Test
    void lastActiveSuperAdminIsProtected() {
        assertThat(AdminPolicy.removesLastSuperAdmin(SUPER_ADMIN, false, 1)).isTrue();
        assertThat(AdminPolicy.removesLastSuperAdmin(SUPER_ADMIN, false, 2)).isFalse();
        assertThat(AdminPolicy.removesLastSuperAdmin(SUPER_ADMIN, true, 1)).isFalse(); // đã khoá sẵn thì không phải "đang hoạt động"
        assertThat(AdminPolicy.removesLastSuperAdmin(ADMIN, false, 1)).isFalse();
    }
}
