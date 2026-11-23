package com.interviewvault.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RoleServiceTest {

    @Test
    void codeFromVietnameseName() {
        assertThat(RoleService.codeFrom("Biên tập viên")).isEqualTo("BIEN_TAP_VIEN");
        assertThat(RoleService.codeFrom("  Đội ngũ  hỗ trợ #1 ")).isEqualTo("DOI_NGU_HO_TRO_1");
        assertThat(RoleService.codeFrom("2024 Mentor")).isEqualTo("ROLE_2024_MENTOR");
        assertThat(RoleService.codeFrom("x")).matches("[A-Z][A-Z0-9_]{1,29}");
        assertThat(RoleService.codeFrom("Người kiểm duyệt nội dung câu hỏi phỏng vấn")).hasSizeLessThanOrEqualTo(30)
            .matches("[A-Z][A-Z0-9_]{1,29}");
    }
}
