package com.interviewvault.admin;

import com.interviewvault.common.ApiException;
import com.interviewvault.domain.AppUser;
import com.interviewvault.repo.UserRepository;
import com.interviewvault.security.Permission;
import com.interviewvault.security.PermissionGroup;
import com.interviewvault.security.RolePermissions;
import com.interviewvault.web.dto.RoleDtos.GroupInfo;
import com.interviewvault.web.dto.RoleDtos.Matrix;
import com.interviewvault.web.dto.RoleDtos.PermissionInfo;
import com.interviewvault.web.dto.RoleDtos.RoleInfo;
import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Vai trò và ma trận phân quyền. Ràng buộc (docs/PERMISSION_MATRIX_PLAN.md mục 3):
 * Super Admin luôn đủ quyền, không sửa được; Khách chỉ bật được quyền guestAllowed; người không phải Super Admin
 * chỉ cấp/thu được quyền mà chính mình có và không tự bỏ quyền quản lý phân quyền của vai trò mình;
 * sửa kèm version (khác → 409); vai trò hệ thống không đổi tên/xoá; vai trò còn người dùng không xoá.
 */
@Service
public class RoleService {

    private final JdbcTemplate jdbc;
    private final RolePermissions rolePerms;
    private final UserRepository users;
    private final AuditService audit;
    private final Clock clock;

    public RoleService(JdbcTemplate jdbc, RolePermissions rolePerms, UserRepository users, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.rolePerms = rolePerms;
        this.users = users;
        this.audit = audit;
        this.clock = clock;
    }

    // ---------------- Đọc ----------------

    public static List<GroupInfo> catalog() {
        return Arrays.stream(PermissionGroup.values()).map(g -> new GroupInfo(g.name(), g.label(), g.menuPath(),
            Arrays.stream(Permission.values()).filter(p -> p.group() == g)
                .map(p -> new PermissionInfo(p.code(), p.label(), p.sensitive(), p.guestAllowed())).toList())).toList();
    }

    @Transactional(readOnly = true)
    public Matrix matrix(UUID actorId) {
        return new Matrix(catalog(), roles(actorId));
    }

    /** Thứ tự: Super Admin (chỉ hiện với Super Admin), Admin, vai trò tự tạo (theo ngày tạo), Developer, Khách. */
    @Transactional(readOnly = true)
    public List<RoleInfo> roles(UUID actorId) {
        AppUser me = actor(actorId);
        boolean seeSuperAdmin = AdminPolicy.canSeeRole(me.getRole(), RolePermissions.SUPER_ADMIN);
        return roles().stream().filter(r -> seeSuperAdmin || !RolePermissions.SUPER_ADMIN.equals(r.code())).toList();
    }

    /** Danh sách đầy đủ tất cả vai trò (nội bộ). */
    private List<RoleInfo> roles() {
        return jdbc.query("""
                select r.code, r.name, r.description, r.is_system, r.version,
                       (select count(*) from app_user u where u.role = r.code) as users
                from app_role r
                order by case r.code when 'SUPER_ADMIN' then 0 when 'ADMIN' then 1 when 'DEVELOPER' then 8 when 'GUEST' then 9 else 5 end,
                         r.created_at, r.code""",
            (rs, i) -> {
                String code = rs.getString(1);
                List<String> perms = rolePerms.of(code).stream().map(Permission::code).toList();
                return new RoleInfo(code, rs.getString(2), rs.getString(3), rs.getBoolean(4),
                    !RolePermissions.SUPER_ADMIN.equals(code), rs.getInt(5), rs.getLong(6), perms);
            });
    }

    public Optional<String> name(String code) {
        return jdbc.query("select name from app_role where code = ?", rs -> rs.next() ? Optional.of(rs.getString(1)) : Optional.empty(), code);
    }

    public boolean exists(String code) {
        return name(code).isPresent();
    }

    // ---------------- Sửa quyền ----------------

    @Transactional
    public RoleInfo updatePermissions(UUID actorId, String code, int version, List<String> addCodes, List<String> removeCodes) {
        AppUser me = actor(actorId);
        if (!AdminPolicy.canSeeRole(me.getRole(), code)) throw notFound();
        RoleRow role = lockRole(code);
        if (RolePermissions.SUPER_ADMIN.equals(code)) throw ApiException.badRequest("Super Admin luôn có toàn quyền, không sửa được");
        if (role.version() != version) throw ApiException.conflict("Ma trận đã được người khác thay đổi. Hãy tải lại rồi sửa tiếp.");
        Set<Permission> add = parse(addCodes);
        Set<Permission> remove = parse(removeCodes);
        if (add.stream().anyMatch(remove::contains)) throw ApiException.badRequest("Một quyền vừa được thêm vừa bị bỏ");
        if (RolePermissions.GUEST.equals(code)) {
            for (Permission p : add) {
                if (!p.guestAllowed()) throw ApiException.badRequest("Khách không thể có quyền \"" + p.label() + "\" (cần đăng nhập)");
            }
        }
        Set<Permission> mine = rolePerms.of(me.getRole());
        if (!RolePermissions.SUPER_ADMIN.equals(me.getRole())) {
            for (Permission p : union(add, remove)) {
                if (!mine.contains(p)) throw ApiException.forbidden("Bạn không thể cấp hoặc thu quyền mà chính bạn không có: " + p.label());
            }
            if (code.equals(me.getRole()) && remove.contains(Permission.ADMIN_ROLES_MANAGE)) {
                throw ApiException.badRequest("Không thể bỏ quyền quản lý phân quyền khỏi vai trò của chính bạn");
            }
        }
        Set<Permission> before = rolePerms.of(code);
        add.removeAll(before);
        remove.retainAll(before);
        if (add.isEmpty() && remove.isEmpty()) return roleInfo(code);

        for (Permission p : add) jdbc.update("insert into role_permission (role_code, permission_code) values (?, ?)", code, p.code());
        for (Permission p : remove) jdbc.update("delete from role_permission where role_code = ? and permission_code = ?", code, p.code());
        bumpVersion(code);
        rolePerms.evictAll();
        audit.log(me, AuditService.UPDATE_ROLE_PERMISSIONS, null, role.name() + ": " + describe(add, remove));
        return roleInfo(code);
    }

    // ---------------- Thêm / sửa / xoá vai trò ----------------

    @Transactional
    public RoleInfo create(UUID actorId, String name, String description, String copyFrom) {
        AppUser me = actor(actorId);
        String trimmed = name.strip();
        requireUniqueName(trimmed, null);
        String code = uniqueCode(codeFrom(trimmed));
        Set<Permission> initial = EnumSet.noneOf(Permission.class);
        if (copyFrom != null && !copyFrom.isBlank()) {
            if (!AdminPolicy.canSeeRole(me.getRole(), copyFrom) || !exists(copyFrom)) {
                throw ApiException.badRequest("Vai trò để chép quyền không tồn tại");
            }
            // Không chép "toàn quyền" của Super Admin sang vai trò khác: hệ thống chỉ có một Super Admin.
            if (RolePermissions.SUPER_ADMIN.equals(copyFrom)) throw ApiException.badRequest("Không chép được quyền của Super Admin");
            initial = rolePerms.of(copyFrom);
            if (!RolePermissions.SUPER_ADMIN.equals(me.getRole())) initial.retainAll(rolePerms.of(me.getRole()));
        }
        jdbc.update("insert into app_role (code, name, description, is_system, version, created_at, updated_at) values (?, ?, ?, false, 0, ?, ?)",
            code, trimmed, blankToNull(description), now(), now());
        for (Permission p : initial) jdbc.update("insert into role_permission (role_code, permission_code) values (?, ?)", code, p.code());
        rolePerms.evictAll();
        audit.log(me, AuditService.CREATE_ROLE, null, trimmed + " (" + code + ")"
            + (copyFrom == null || copyFrom.isBlank() ? "" : ", chép " + initial.size() + " quyền từ " + name(copyFrom).orElse(copyFrom)));
        return roleInfo(code);
    }

    @Transactional
    public RoleInfo update(UUID actorId, String code, int version, String name, String description) {
        AppUser me = actor(actorId);
        if (!AdminPolicy.canSeeRole(me.getRole(), code)) throw notFound();
        RoleRow role = lockRole(code);
        if (role.system()) throw ApiException.badRequest("Không đổi tên vai trò có sẵn của hệ thống");
        if (role.version() != version) throw ApiException.conflict("Vai trò đã được người khác thay đổi. Hãy tải lại.");
        String trimmed = name.strip();
        requireUniqueName(trimmed, code);
        jdbc.update("update app_role set name = ?, description = ? where code = ?", trimmed, blankToNull(description), code);
        bumpVersion(code);
        audit.log(me, AuditService.UPDATE_ROLE, null, role.name() + (role.name().equals(trimmed) ? "" : " → " + trimmed));
        return roleInfo(code);
    }

    @Transactional
    public void delete(UUID actorId, String code) {
        AppUser me = actor(actorId);
        if (!AdminPolicy.canSeeRole(me.getRole(), code)) throw notFound();
        RoleRow role = lockRole(code);
        if (role.system()) throw ApiException.badRequest("Không xoá được vai trò có sẵn của hệ thống");
        long holders = users.countByRole(code);
        if (holders > 0) throw ApiException.conflict("Vai trò còn " + holders + " người dùng. Hãy chuyển họ sang vai trò khác trước.");
        jdbc.update("delete from app_role where code = ?", code);
        rolePerms.evictAll();
        audit.log(me, AuditService.DELETE_ROLE, null, role.name() + " (" + code + ")");
    }

    // ---------------- Tiện ích ----------------

    private record RoleRow(String code, String name, boolean system, int version) {}

    private RoleRow lockRole(String code) {
        RoleRow r = jdbc.query("select code, name, is_system, version from app_role where code = ? for update",
            rs -> rs.next() ? new RoleRow(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getInt(4)) : null, code);
        if (r == null) throw notFound();
        return r;
    }

    private RoleInfo roleInfo(String code) {
        return roles().stream().filter(r -> r.code().equals(code)).findFirst().orElseThrow(RoleService::notFound);
    }

    private static ApiException notFound() {
        return ApiException.notFound("Không tìm thấy vai trò");
    }

    private void bumpVersion(String code) {
        jdbc.update("update app_role set version = version + 1, updated_at = ? where code = ?", now(), code);
    }

    private void requireUniqueName(String name, String exceptCode) {
        Integer n = jdbc.queryForObject("select count(*) from app_role where lower(name) = lower(?) and code <> ?",
            Integer.class, name, exceptCode == null ? "" : exceptCode);
        if (n != null && n > 0) throw ApiException.conflict("Đã có vai trò tên \"" + name + "\"");
    }

    private String uniqueCode(String base) {
        String code = base;
        for (int i = 2; exists(code); i++) {
            String suffix = "_" + i;
            code = base.substring(0, Math.min(base.length(), 30 - suffix.length())) + suffix;
        }
        return code;
    }

    /** "Biên tập viên" → "BIEN_TAP_VIEN" (khớp ràng buộc ^[A-Z][A-Z0-9_]{1,29}$). */
    static String codeFrom(String name) {
        String ascii = Normalizer.normalize(name.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD)
            .replaceAll("\\p{M}+", "");
        String code = ascii.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_").replaceAll("^_+|_+$", "");
        if (code.isEmpty() || !Character.isLetter(code.charAt(0))) code = "ROLE_" + code;
        if (code.length() < 2) code = code + "_X";
        return code.length() > 30 ? code.substring(0, 30).replaceAll("_+$", "") : code;
    }

    private static Set<Permission> parse(List<String> codes) {
        Set<Permission> out = EnumSet.noneOf(Permission.class);
        if (codes == null) return out;
        for (String c : codes) out.add(Permission.of(c).orElseThrow(() -> ApiException.badRequest("Mã quyền không tồn tại: " + c)));
        return out;
    }

    private static Set<Permission> union(Set<Permission> a, Set<Permission> b) {
        Set<Permission> u = new LinkedHashSet<>(a);
        u.addAll(b);
        return u;
    }

    private static String describe(Set<Permission> add, Set<Permission> remove) {
        List<String> parts = new ArrayList<>();
        if (!add.isEmpty()) parts.add("thêm " + add.stream().map(Permission::code).collect(Collectors.joining(", ")));
        if (!remove.isEmpty()) parts.add("bỏ " + remove.stream().map(Permission::code).collect(Collectors.joining(", ")));
        return String.join("; ", parts);
    }

    private AppUser actor(UUID id) {
        return users.findById(id).orElseThrow(() -> ApiException.unauthorized("Tài khoản không tồn tại"));
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant());
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
