package com.interviewvault.admin;

import com.interviewvault.common.ApiException;
import com.interviewvault.common.PageResponse;
import com.interviewvault.config.UserAccessCache;
import com.interviewvault.content.ContentImporter;
import com.interviewvault.content.ContentImporter.ImportReport;
import com.interviewvault.content.ExamImporter;
import com.interviewvault.config.AppProperties;
import com.interviewvault.domain.AppUser;
import com.interviewvault.repo.RefreshTokenRepository;
import com.interviewvault.repo.UserRepository;
import com.interviewvault.security.Permission;
import com.interviewvault.security.RolePermissions;
import com.interviewvault.service.ProgressService;
import com.interviewvault.tutor.TutorProperties;
import com.interviewvault.tutor.TutorQuestion;
import com.interviewvault.tutor.TutorQuestionRepository;
import com.interviewvault.tutor.TutorReport;
import com.interviewvault.tutor.TutorReportRepository;
import com.interviewvault.web.dto.AdminDtos.AiSettingsView;
import com.interviewvault.web.dto.AdminDtos.AuditRow;
import com.interviewvault.web.dto.AdminDtos.ContentStatus;
import com.interviewvault.web.dto.AdminDtos.ReportRow;
import com.interviewvault.web.dto.AdminDtos.Stats;
import com.interviewvault.web.dto.AdminDtos.UserRow;
import com.interviewvault.web.dto.ActivityDtos.UserDetail;
import jakarta.persistence.criteria.Predicate;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Nghiệp vụ khu Quản trị. Mọi thao tác thay đổi đều kiểm tra {@link AdminPolicy}, ghi nhật ký,
 * và với khoá/đổi vai trò thì thu hồi phiên + xoá cache quyền để có hiệu lực ngay.
 */
@Service
public class AdminService {

    private static final ZoneId ZONE = ZoneId.of(ProgressService.DEFAULT_TIMEZONE);

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final UserAccessCache accessCache;
    private final AuditService audit;
    private final AuditLogRepository auditRepo;
    private final SettingsService settings;
    private final TutorProperties tutorProps;
    private final TutorReportRepository reports;
    private final TutorQuestionRepository tutorQuestions;
    private final ContentImporter importer;
    private final ExamImporter examImporter;
    private final AppProperties appProps;
    private final ContentStatusTracker tracker;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final RolePermissions rolePerms;
    private final RoleService roles;

    public AdminService(UserRepository users, RefreshTokenRepository refreshTokens, UserAccessCache accessCache,
                        AuditService audit, AuditLogRepository auditRepo, SettingsService settings, TutorProperties tutorProps,
                        TutorReportRepository reports, TutorQuestionRepository tutorQuestions, ContentImporter importer,
                        ExamImporter examImporter, AppProperties appProps, ContentStatusTracker tracker,
                        JdbcTemplate jdbc, Clock clock, RolePermissions rolePerms, RoleService roles) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.accessCache = accessCache;
        this.audit = audit;
        this.auditRepo = auditRepo;
        this.settings = settings;
        this.tutorProps = tutorProps;
        this.reports = reports;
        this.tutorQuestions = tutorQuestions;
        this.importer = importer;
        this.examImporter = examImporter;
        this.appProps = appProps;
        this.tracker = tracker;
        this.jdbc = jdbc;
        this.clock = clock;
        this.rolePerms = rolePerms;
        this.roles = roles;
    }

    // ---------------- Người dùng ----------------

    @Transactional(readOnly = true)
    public PageResponse<UserRow> listUsers(UUID actorId, String q, String role, Boolean locked, int page, int size) {
        AppUser me = actor(actorId);
        boolean seeSuperAdmin = AdminPolicy.canSeeRole(me.getRole(), RolePermissions.SUPER_ADMIN);
        Specification<AppUser> spec = (root, query, cb) -> {
            List<Predicate> ps = new ArrayList<>();
            if (!seeSuperAdmin) ps.add(cb.notEqual(root.get("role"), RolePermissions.SUPER_ADMIN));
            if (q != null && !q.isBlank()) {
                String like = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
                ps.add(cb.or(cb.like(cb.lower(root.get("email")), like), cb.like(cb.lower(root.get("displayName")), like)));
            }
            if (role != null && !role.isBlank()) ps.add(cb.equal(root.get("role"), role.strip()));
            if (locked != null) ps.add(cb.equal(root.get("locked"), locked));
            return cb.and(ps.toArray(Predicate[]::new));
        };
        Page<AppUser> p = users.findAll(spec, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100),
            Sort.by(Sort.Direction.DESC, "createdAt")));
        List<UUID> visibleIds = p.getContent().stream()
            .filter(u -> AdminPolicy.canViewActivitySummary(me.getRole(), u.getRole()))
            .map(AppUser::getId).toList();
        Map<UUID, Integer> usage = aiUsageToday(visibleIds);
        List<UserRow> rows = p.getContent().stream().map(u -> toRow(me, u, usage.getOrDefault(u.getId(), 0))).toList();
        return new PageResponse<>(rows, p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }

    /** Đầu trang Hoạt động của một người dùng. */
    @Transactional(readOnly = true)
    public UserDetail detail(UUID actorId, UUID targetId, boolean canViewActivity) {
        AppUser me = actor(actorId);
        AppUser target = visibleTarget(me, targetId);
        int aiUsed = AdminPolicy.canViewActivitySummary(me.getRole(), target.getRole())
            ? aiUsageToday(List.of(target.getId())).getOrDefault(target.getId(), 0) : 0;
        return new UserDetail(toRow(me, target, aiUsed),
            canViewActivity ? target.getDailyGoalMinutes() : 0,
            canViewActivity ? target.getInterviewDate() : null, canViewActivity);
    }

    @Transactional
    public UserRow lock(UUID actorId, UUID targetId, String reason) {
        AppUser me = actor(actorId);
        AppUser target = visibleTarget(me, targetId);
        requireManage(me, target);
        if (target.isLocked()) throw ApiException.conflict("Tài khoản đã bị khoá");
        if (AdminPolicy.removesLastSuperAdmin(target.getRole(), target.isLocked(), users.countByRoleAndLockedFalse(RolePermissions.SUPER_ADMIN))) {
            throw ApiException.conflict("Không thể khoá Super Admin cuối cùng");
        }
        target.lock(reason.trim(), clock.instant());
        refreshTokens.revokeAllForUser(target.getId(), clock.instant());
        accessCache.evict(target.getId());
        audit.log(me, AuditService.LOCK_USER, target, "Lý do: " + reason.trim());
        return toRow(me, target, aiUsageToday(List.of(target.getId())).getOrDefault(target.getId(), 0));
    }

    @Transactional
    public UserRow unlock(UUID actorId, UUID targetId) {
        AppUser me = actor(actorId);
        AppUser target = visibleTarget(me, targetId);
        requireManage(me, target);
        if (!target.isLocked()) throw ApiException.conflict("Tài khoản đang không bị khoá");
        target.unlock();
        accessCache.evict(target.getId());
        audit.log(me, AuditService.UNLOCK_USER, target, null);
        return toRow(me, target, aiUsageToday(List.of(target.getId())).getOrDefault(target.getId(), 0));
    }

    @Transactional
    public UserRow resetAiQuota(UUID actorId, UUID targetId) {
        AppUser me = actor(actorId);
        AppUser target = visibleTarget(me, targetId);
        requireManage(me, target);
        target.resetAiQuota(clock.instant());
        audit.log(me, AuditService.RESET_AI_QUOTA, target, "Đã dùng trước khi đặt lại: "
            + aiUsageToday(List.of(target.getId())).getOrDefault(target.getId(), 0) + " lượt");
        return toRow(me, target, 0);
    }

    @Transactional
    public UserRow changeRole(UUID actorId, UUID targetId, String roleCode) {
        AppUser me = actor(actorId);
        AppUser target = visibleTarget(me, targetId);
        String newRole = roleCode.strip();
        if (!AdminPolicy.canSeeRole(me.getRole(), newRole)) {
            throw ApiException.badRequest("Vai trò không tồn tại");
        }
        String newName = roles.name(newRole).orElseThrow(() -> ApiException.badRequest("Vai trò không tồn tại"));
        requireManage(me, target);
        if (!AdminPolicy.canChangeRoleOf(target.getRole())) {
            throw ApiException.forbidden("Không đổi được vai trò của Super Admin: hệ thống chỉ có một Super Admin");
        }
        if (!AdminPolicy.canAssignRole(me.getRole(), rolePerms.of(me.getRole()), newRole, rolePerms.of(newRole))) {
            throw ApiException.forbidden(RolePermissions.SUPER_ADMIN.equals(newRole)
                ? "Hệ thống chỉ có một Super Admin, không gán thêm được"
                : RolePermissions.GUEST.equals(newRole) ? "Không gán được vai trò Khách cho tài khoản"
                : "Bạn không thể gán vai trò có quyền nhạy cảm mà chính bạn không có");
        }
        String old = target.getRole();
        if (old.equals(newRole)) return toRow(me, target, aiUsageToday(List.of(target.getId())).getOrDefault(target.getId(), 0));
        if (!RolePermissions.SUPER_ADMIN.equals(newRole) && AdminPolicy.removesLastSuperAdmin(old, target.isLocked(),
                users.countByRoleAndLockedFalse(RolePermissions.SUPER_ADMIN))) {
            throw ApiException.conflict("Không thể hạ quyền Super Admin cuối cùng");
        }
        target.changeRole(newRole);
        refreshTokens.revokeAllForUser(target.getId(), clock.instant());
        accessCache.evict(target.getId());
        audit.log(me, AuditService.CHANGE_ROLE, target, roles.name(old).orElse(old) + " → " + newName);
        return toRow(me, target, aiUsageToday(List.of(target.getId())).getOrDefault(target.getId(), 0));
    }

    // ---------------- Thống kê ----------------

    @Transactional(readOnly = true)
    public Stats stats(UUID actorId) {
        AppUser me = actor(actorId);
        boolean seeSuperAdmin = AdminPolicy.canSeeRole(me.getRole(), RolePermissions.SUPER_ADMIN);
        Instant now = clock.instant();
        Instant today = LocalDate.now(clock.withZone(ZONE)).atStartOfDay(ZONE).toInstant();
        Instant week = now.minus(Duration.ofDays(7));
        Map<String, Long> byRole = new LinkedHashMap<>();
        String roleFilter = seeSuperAdmin ? "r.code <> 'GUEST'" : "r.code not in ('GUEST', 'SUPER_ADMIN')";
        jdbc.query("select r.code, count(u.id) from app_role r left join app_user u on u.role = r.code "
                + "where " + roleFilter + " group by r.code, r.created_at order by r.created_at, r.code",
            rs -> { byRole.put(rs.getString(1), rs.getLong(2)); });
        String userFilter = seeSuperAdmin ? "" : " and role <> 'SUPER_ADMIN'";
        String notSaUser = seeSuperAdmin ? "" : " and user_id not in (select id from app_user where role = 'SUPER_ADMIN')";
        return new Stats(byRole,
            count("select count(*) from app_user where locked" + userFilter),
            count("select count(*) from app_user where created_at >= ?" + userFilter, ts(week)),
            count("select count(*) from app_user where last_login_at >= ?" + userFilter, ts(today)),
            count("select count(*) from app_user where last_login_at >= ?" + userFilter, ts(week)),
            aiCalls(today, notSaUser), aiCalls(week, notSaUser),
            count("select coalesce(sum(input_tokens + output_tokens), 0) from tutor_question where created_at >= ?" + notSaUser, ts(today))
                + count("select coalesce(sum(input_tokens + output_tokens), 0) from tutor_answer where created_at >= ?" + notSaUser, ts(today)),
            count("select count(*) from tutor_session where started_at >= ?" + notSaUser, ts(today)),
            count("select count(*) from exam_attempt where status = 'SUBMITTED' and submitted_at >= ?" + notSaUser, ts(week)),
            reports.countByStatus(TutorReport.OPEN));
    }

    private long aiCalls(Instant since, String userFilter) {
        return count("select count(*) from tutor_question where created_at >= ?" + userFilter, ts(since))
            + count("select count(*) from tutor_answer where provider is not null and created_at >= ?" + userFilter, ts(since));
    }

    // ---------------- Nội dung ----------------

    @Transactional(readOnly = true)
    public ContentStatus contentStatus(UUID actorId) {
        AppUser me = actor(actorId);
        boolean seeSuperAdmin = AdminPolicy.canSeeRole(me.getRole(), RolePermissions.SUPER_ADMIN);
        ContentStatusTracker.LastImport last = tracker.last();
        String trigger = last == null ? null : (last.bySuperAdmin() && !seeSuperAdmin ? "Hệ thống" : last.trigger());
        return new ContentStatus(count("select count(*) from article"), count("select count(*) from question"),
            count("select count(*) from quiz_question"), count("select count(*) from exam"), count("select count(*) from exam_question"),
            last == null ? null : last.at(), trigger, last == null ? null : last.ok(),
            last == null ? null : last.summary(), last == null ? null : last.error());
    }

    /** Nạp lại nội dung (bài viết, câu hỏi, trắc nghiệm) và bài thi; ghi trạng thái và nhật ký. */
    public ContentStatus reloadContent(UUID actorId) {
        AppUser me = actor(actorId);
        boolean bySa = RolePermissions.SUPER_ADMIN.equals(me.getRole());
        Instant at = clock.instant();
        try {
            ImportReport r = importer.importAll();
            int exams = examImporter.importAll(Path.of(appProps.content().path()));
            String summary = r.articlesTotal() + " bài viết, " + r.questionsTotal() + " câu hỏi, " + r.quizzesTotal()
                + " câu trắc nghiệm, " + exams + " bài thi (" + r.millis() + " ms)";
            tracker.record(new ContentStatusTracker.LastImport(at, "Nạp lại bởi " + me.getEmail(), bySa, true, summary, null));
            auditInTx(me, AuditService.RELOAD_CONTENT, null, summary);
        } catch (RuntimeException e) {
            tracker.record(new ContentStatusTracker.LastImport(at, "Nạp lại bởi " + me.getEmail(), bySa, false, null, e.getMessage()));
            auditInTx(me, AuditService.RELOAD_CONTENT, null, "Lỗi: " + e.getMessage());
            throw ApiException.badRequest("Nạp nội dung thất bại: " + e.getMessage());
        }
        return contentStatus(actorId);
    }

    /** Ghi nhật ký ngoài giao dịch nạp nội dung (repository tự mở giao dịch riêng). */
    private void auditInTx(AppUser actor, String action, AppUser target, String detail) {
        audit.log(actor, action, target, detail);
    }

    // ---------------- Báo cáo câu hỏi AI sai ----------------

    @Transactional(readOnly = true)
    public PageResponse<ReportRow> reports(UUID actorId, String status, int page, int size) {
        AppUser me = actor(actorId);
        PageRequest pr = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 50));
        Page<TutorReport> p = status == null || status.isBlank() || "ALL".equalsIgnoreCase(status)
            ? reports.findAllByOrderByCreatedAtDesc(pr) : reports.findByStatusOrderByCreatedAtDesc(status.toUpperCase(Locale.ROOT), pr);
        Map<UUID, TutorQuestion> qs = tutorQuestions.findAllById(p.getContent().stream().map(TutorReport::getQuestionId).toList())
            .stream().collect(Collectors.toMap(TutorQuestion::getId, Function.identity()));
        Map<UUID, AppUser> reporters = users.findAllById(p.getContent().stream().map(TutorReport::getUserId).distinct().toList())
            .stream().collect(Collectors.toMap(AppUser::getId, Function.identity()));
        List<ReportRow> rows = p.getContent().stream().map(r -> {
            TutorQuestion q = qs.get(r.getQuestionId());
            AppUser reporter = reporters.get(r.getUserId());
            String reporterEmail = reporter != null && AdminPolicy.canSeeRole(me.getRole(), reporter.getRole())
                ? reporter.getEmail() : null;
            return new ReportRow(r.getId(), r.getStatus(), r.getReason(), r.getCreatedAt(), reporterEmail,
                r.getQuestionId(), q == null ? null : q.getTopic(), q == null ? null : q.getLevel(),
                q == null ? null : q.getQuestionMd(), q == null ? List.of() : q.getReference().keyPoints(),
                q == null ? null : q.getReference().modelAnswer(), r.getResolutionNote(), r.getResolvedAt());
        }).toList();
        return new PageResponse<>(rows, p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }

    @Transactional
    public void resolveReport(UUID actorId, UUID reportId, String status, String note) {
        AppUser me = actor(actorId);
        TutorReport r = reports.findById(reportId).orElseThrow(() -> ApiException.notFound("Không tìm thấy báo cáo"));
        String st = status == null ? TutorReport.RESOLVED : status;
        r.resolve(st, note == null ? null : note.trim(), me.getId(), clock.instant());
        audit.log(me, AuditService.RESOLVE_REPORT, null, "Báo cáo " + reportId + " → " + st + (note == null || note.isBlank() ? "" : ": " + note.trim()));
    }

    // ---------------- Cài đặt AI ----------------

    @Transactional(readOnly = true)
    public AiSettingsView aiSettings(UUID actorId) {
        AppUser me = actor(actorId);
        SettingsService.AiSettings s = settings.ai();
        List<String> providers = tutorProps.providers() == null ? List.of("gemini") : tutorProps.providers();
        String primary = providers.isEmpty() || "gemini".equalsIgnoreCase(providers.get(0).trim())
            ? tutorProps.gemini().model() : tutorProps.openai().model();
        return new AiSettingsView(s.enabled(), s.dailyLimit(), providers, primary, rolePerms.has(me.getRole(), Permission.ADMIN_AI_EDIT));
    }

    @Transactional
    public AiSettingsView updateAiSettings(UUID actorId, boolean enabled, int dailyLimit) {
        AppUser me = actor(actorId);
        SettingsService.AiSettings before = settings.ai();
        settings.updateAi(enabled, dailyLimit, me.getId());
        audit.log(me, AuditService.UPDATE_AI_SETTINGS, null, "Luyện tự luận với AI: " + onOff(before.enabled()) + " → " + onOff(enabled)
            + ", hạn mức/ngày: " + before.dailyLimit() + " → " + dailyLimit);
        return aiSettings(actorId);
    }

    // ---------------- Nhật ký ----------------

    @Transactional(readOnly = true)
    public PageResponse<AuditRow> audit(UUID actorId, int page, int size) {
        AppUser me = actor(actorId);
        PageRequest pr = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        Page<AuditLog> p;
        if (rolePerms.has(me.getRole(), Permission.ADMIN_AUDIT_ALL)) {
            p = AdminPolicy.canViewAuditOf(me.getRole(), RolePermissions.SUPER_ADMIN)
                ? auditRepo.findAllByOrderByCreatedAtDesc(pr)
                : auditRepo.findExcludingRole(RolePermissions.SUPER_ADMIN, pr);
        } else {
            p = auditRepo.findByActorIdOrderByCreatedAtDesc(me.getId(), pr);
        }
        List<AuditRow> rows = p.getContent().stream().map(a -> new AuditRow(a.getId(), a.getActorEmail(), a.getActorRole(),
            a.getAction(), a.getTargetEmail(), a.getDetail(), a.getCreatedAt())).toList();
        return new PageResponse<>(rows, p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }

    // ---------------- Tiện ích ----------------

    private AppUser actor(UUID id) {
        // Quyền theo chức năng đã kiểm tra ở @PreAuthorize của từng endpoint.
        return users.findById(id).orElseThrow(() -> ApiException.unauthorized("Tài khoản không tồn tại"));
    }

    private AppUser visibleTarget(AppUser me, UUID id) {
        AppUser target = users.findById(id).orElseThrow(() -> ApiException.notFound("Không tìm thấy người dùng"));
        if (!AdminPolicy.canSeeRole(me.getRole(), target.getRole())) {
            throw ApiException.notFound("Không tìm thấy người dùng");
        }
        return target;
    }

    private boolean canManage(AppUser me, AppUser target) {
        return AdminPolicy.canManageAccount(me.getRole(), rolePerms.of(me.getRole()), me.getId(),
            target.getRole(), rolePerms.of(target.getRole()), target.getId());
    }

    private void requireManage(AppUser me, AppUser target) {
        if (!canManage(me, target)) {
            throw ApiException.forbidden(me.getId().equals(target.getId())
                ? "Không thể thao tác trên tài khoản của chính mình"
                : "Bạn không thể thao tác với tài khoản có quyền cao hơn mình");
        }
    }

    private UserRow toRow(AppUser me, AppUser u, int aiUsed) {
        boolean manage = canManage(me, u);
        boolean showActivity = AdminPolicy.canViewActivitySummary(me.getRole(), u.getRole());
        return new UserRow(u.getId(), u.getEmail(), u.getDisplayName(), u.getRole(),
            roles.name(u.getRole()).orElse(u.getRole()), u.isLocked(), u.getLockedReason(),
            u.getLockedAt(), u.getCreatedAt(), showActivity ? u.getLastLoginAt() : null,
            showActivity ? aiUsed : null, manage,
            manage && rolePerms.has(me.getRole(), Permission.ADMIN_USERS_ROLE) && AdminPolicy.canChangeRoleOf(u.getRole()));
    }

    /** Lượt AI đã dùng hôm nay (giờ Việt Nam), tính từ lần đặt lại hạn mức nếu có. */
    private Map<UUID, Integer> aiUsageToday(List<UUID> ids) {
        Map<UUID, Integer> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        Timestamp today = ts(LocalDate.now(clock.withZone(ZONE)).atStartOfDay(ZONE).toInstant());
        String in = ids.stream().map(x -> "?").collect(Collectors.joining(","));
        String since = "greatest(?, coalesce(u.ai_quota_reset_at, '-infinity'::timestamptz))";
        jdbc.query("select u.id, "
                + "(select count(*) from tutor_question q where q.user_id = u.id and q.created_at >= " + since + ") + "
                + "(select count(*) from tutor_answer a where a.user_id = u.id and a.provider is not null and a.created_at >= " + since + ") "
                + "from app_user u where u.id in (" + in + ")",
            ps -> {
                int i = 1;
                ps.setTimestamp(i++, today);
                ps.setTimestamp(i++, today);
                for (UUID id : ids) ps.setObject(i++, id);
            },
            rs -> { out.put((UUID) rs.getObject(1), rs.getInt(2)); });
        return out;
    }

    private long count(String sql, Object... args) {
        Long v = jdbc.queryForObject(sql, Long.class, args);
        return v == null ? 0 : v;
    }

    private static String onOff(boolean b) {
        return b ? "bật" : "tắt";
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }
}
