package com.interviewvault.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.interviewvault.web.AdminController;
import com.interviewvault.web.ArticleChatController;
import com.interviewvault.web.AuthController;
import com.interviewvault.web.ContentController;
import com.interviewvault.web.ExamController;
import com.interviewvault.web.MeController;
import com.interviewvault.web.MockController;
import com.interviewvault.web.ReviewController;
import com.interviewvault.web.RoleController;
import com.interviewvault.web.TutorController;
import com.interviewvault.web.UserActivityController;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RequestMapping;

/** Mỗi endpoint phải gắn mã quyền có thật; quyền seed trong migration phải có trong danh mục. */
class PermissionCatalogTest {

    private static final List<Class<?>> CONTROLLERS = List.of(ContentController.class, MeController.class, ExamController.class,
        ReviewController.class, MockController.class, TutorController.class, AdminController.class, RoleController.class,
        UserActivityController.class, ArticleChatController.class);

    /** Endpoint không cần mã quyền: đăng ký/đăng nhập, thông tin tài khoản, và quyền của chính mình. */
    private static final Set<String> OPEN = Set.of("AuthController.*", "RoleController.mine");

    private static final Pattern CODE = Pattern.compile("'([a-z]+(?:\\.[a-z]+)+)'");

    @Test
    void everyEndpointRequiresKnownPermission() {
        Set<String> used = new HashSet<>();
        List<String> missing = new ArrayList<>();
        for (Class<?> c : CONTROLLERS) {
            for (Method m : c.getDeclaredMethods()) {
                if (!AnnotatedElementUtils.hasAnnotation(m, RequestMapping.class)) continue;
                String name = c.getSimpleName() + "." + m.getName();
                PreAuthorize pa = m.getAnnotation(PreAuthorize.class);
                if (pa == null) {
                    if (!OPEN.contains(name)) missing.add(name);
                    continue;
                }
                Matcher mt = CODE.matcher(pa.value());
                boolean any = false;
                while (mt.find()) {
                    any = true;
                    assertThat(Permission.of(mt.group(1))).as("%s dùng mã %s", name, mt.group(1)).isPresent();
                    used.add(mt.group(1));
                }
                assertThat(any).as("%s: @PreAuthorize không có mã quyền", name).isTrue();
            }
        }
        assertThat(missing).as("endpoint thiếu @PreAuthorize").isEmpty();
        // Kiểm tra trong thân hàm thay vì annotation: ContentController.question bỏ đáp án khi thiếu quyền.
        used.add(Permission.QUESTIONS_ANSWER.code());
        // Mọi mã trong danh mục đều chặn ít nhất một endpoint (không có quyền "chết").
        assertThat(used).containsAll(Arrays.stream(Permission.values()).map(Permission::code).toList());
    }

    @Test
    void authControllerStaysOpen() {
        for (Method m : AuthController.class.getDeclaredMethods()) {
            assertThat(m.getAnnotation(PreAuthorize.class)).as(m.getName()).isNull();
        }
    }

    @Test
    void catalogIsConsistent() {
        Set<String> codes = new HashSet<>();
        for (Permission p : Permission.values()) assertThat(codes.add(p.code())).as(p.code()).isTrue();
        for (PermissionGroup g : PermissionGroup.values()) {
            assertThat(Arrays.stream(Permission.values()).anyMatch(p -> p.group() == g)).as(g.name()).isTrue();
        }
        Set<Permission> guest = EnumSet.noneOf(Permission.class);
        for (Permission p : Permission.values()) if (p.guestAllowed()) guest.add(p);
        assertThat(guest).containsExactlyInAnyOrder(Permission.ARTICLES_READ, Permission.QUIZ_TAKE);
    }

    @Test
    void migrationSeedsOnlyKnownCodes() throws IOException {
        String sql;
        try (InputStream in = getClass().getResourceAsStream("/db/migration/V8__permissions.sql")) {
            assertThat(in).isNotNull();
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Matcher m = CODE.matcher(sql);
        int n = 0;
        while (m.find()) {
            assertThat(Permission.of(m.group(1))).as(m.group(1)).isPresent();
            n++;
        }
        assertThat(n).isEqualTo(24 + 15 + 2); // Admin, Developer, Khách theo ma trận đã duyệt
    }
}
