package com.interviewvault.admin;

import com.interviewvault.common.ApiException;
import com.interviewvault.common.PageResponse;
import com.interviewvault.config.UserAccessCache;
import com.interviewvault.content.ContentImporter;
import com.interviewvault.content.ContentImporter.ImportReport;
import com.interviewvault.content.ExamImporter;
import com.interviewvault.config.AppProperties;
import com.interviewvault.domain.AppUser;
import com.interviewvault.domain.Role;
import com.interviewvault.repo.RefreshTokenRepository;
import com.interviewvault.repo.UserRepository;
import com.interviewvault.service.ProgressService;
import com.interviewvault.tutor.TutorProperties;
import com.interviewvault.tutor.TutorQuestion;
import com.interviewvault.tutor.TutorQuestionRepository;
import com.interviewvault.tutor.TutorReport;
import com.interviewvault.tutor.TutorReportRepository;
import com.interviewvault.web.dto.AdminDtos.AiSettingsView;
import com.interviewvault.web.dto.AdminDtos.AuditRow;
import com.interviewvault.web.dto.AdminDtos.ContentStatus;
import com.interviewvault.web.dto.AdminDtos.Permissions;
import com.interviewvault.web.dto.AdminDtos.ReportRow;
import com.interviewvault.web.dto.AdminDtos.Stats;
import com.interviewvault.web.dto.AdminDtos.UserRow;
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

    public AdminService(UserRepository users, RefreshTokenRepository refreshTokens, UserAccessCache accessCache,
                        AuditService audit, AuditLogRepository auditRepo, SettingsService settings, TutorProperties tutorProps,
                        TutorReportRepository reports, TutorQuestionRepository tutorQuestions, ContentImporter importer,
                        ExamImporter examImporter, AppProperties appProps, ContentStatusTracker tracker,
                        JdbcTemplate jdbc, Clock clock) {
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
    }

    // ---------------- Quyền của người đang đăng nhập ----------------

    @Transactional(readOnly = true)
    public Permissions permissions(UUID actorId) {
        Role r = actor(actorId).roleEnum();
        return new Permissions(r.name(), r.isStaff(), r == Role.SUPER_ADMIN, r == Role.SUPER_ADMIN, r == Role.SUPER_ADMIN);
    }

    // ---------------- Người dùng ----------------

    @Transactional(readOnly = true)
    public PageResponse<UserRow> listUsers(UUID actorId, String q, String role, Boolean locked, int page, int size) {
        AppUser me = actor(actorId);
        Specification<AppUser> spec = (root, query, cb) -> {
            List<Predicate> ps = new ArrayList<>();
            if (q != null && !q.isBlank()) {
                String like = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
                ps.add(cb.or(cb.like(cb.lower(root.get("email")), like), cb.like(cb.lower(root.get("displayName")), like)));
            }
            Role.parse(role).ifPresent(r -> ps.add(cb.equal(root.get("role"), r.name())));
            if (locked != null) ps.add(cb.equal(root.get("locked"), locked));
            return cb.and(ps.toArray(Predicate[]::new));
        };
        Page<AppUser> p = users.findAll(spec, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100),
            Sort.by(Sort.Direction.DESC, "createdAt")));
        Map<UUID, Integer> usage = aiUsageToday(p.getContent().stream().map(AppUser::getId).toList());
        List<UserRow> rows = p.getContent().stream().map(u -> toRow(me, u, usage.getOrDefault(u.getId(), 0))).toList();
        return new PageResponse<>(rows, p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }

    @Transactional
    public UserRow lock(UUID actorId, UUID targetId, String reason) {
        AppUser me = actor(actorId);
        AppUser target = target(targetId);
        requireManage(me, target);
        if (target.isLocked()) throw ApiException.conflict("Tài khoản đã bị khoá");
        if (AdminPolicy.removesLastSuperAdmin(target.roleEnum(), target.isLocked(), users.countByRoleAndLockedFalse(Role.SUPER_ADMIN.name()))) {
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
        AppUser target = target(targetId);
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
        AppUser target = target(targetId);
        requireManage(me, target);
        target.resetAiQuota(clock.instant());
        audit.log(me, AuditService.RESET_AI_QUOTA, target, "Đã dùng trước khi đặt lại: "
            + aiUsageToday(List.of(target.getId())).getOrDefault(target.getId(), 0) + " lượt");
        return toRow(me, target, 0);
    }

    @Transactional
    public UserRow changeRole(UUID actorId, UUID targetId, String roleName) {
        AppUser me = actor(actorId);
        AppUser target = target(targetId);
        Role newRole = Role.parse(roleName).orElseThrow(() -> ApiException.badRequest("Vai trò không hợp lệ"));
        if (!AdminPolicy.canChangeRole(me.roleEnum(), me.getId(), target.getId())) {
            throw ApiException.forbidden(me.getId().equals(target.getId())
                ? "Không thể tự đổi vai trò của chính mình" : "Chỉ Super Admin được đổi vai trò");
        }
        Role old = target.roleEnum();
        if (old == newRole) return toRow(me, target, aiUsageToday(List.of(target.getId())).getOrDefault(target.getId(), 0));
        if (newRole != Role.SUPER_ADMIN && AdminPolicy.removesLastSuperAdmin(old, target.isLocked(),
                users.countByRoleAndLockedFalse(Role.SUPER_ADMIN.name()))) {
            throw ApiException.conflict("Không thể hạ quyền Super Admin cuối cùng");
        }
        target.changeRole(newRole);
        refreshTokens.revokeAllForUser(target.getId(), clock.instant());
        accessCache.evict(target.getId());
        audit.log(me, AuditService.CHANGE_ROLE, target, old.displayName() + " → " + newRole.displayName());
        return toRow(me, target, aiUsageToday(List.of(target.getId())).getOrDefault(target.getId(), 0));
    }

    // ---------------- Thống kê ----------------

    @Transactional(readOnly = true)
    public Stats stats() {
        Instant now = clock.instant();
        Instant today = LocalDate.now(clock.withZone(ZONE)).atStartOfDay(ZONE).toInstant();
        Instant week = now.minus(Duration.ofDays(7));
        Map<String, Long> byRole = new LinkedHashMap<>();
        for (Role r : Role.values()) byRole.put(r.name(), 0L);
        jdbc.query("select role, count(*) from app_user group by role", rs -> { byRole.put(rs.getString(1), rs.getLong(2)); });
        return new Stats(byRole,
            count("select count(*) from app_user where locked"),
            count("select count(*) from app_user where created_at >= ?", ts(week)),
            count("select count(*) from app_user where last_login_at >= ?", ts(today)),
            count("select count(*) from app_user where last_login_at >= ?", ts(week)),
            aiCalls(today), aiCalls(week),
            count("select coalesce(sum(input_tokens + output_tokens), 0) from tutor_question where created_at >= ?", ts(today))
                + count("select coalesce(sum(input_tokens + output_tokens), 0) from tutor_answer where created_at >= ?", ts(today)),
            count("select count(*) from tutor_session where started_at >= ?", ts(today)),
            count("select count(*) from exam_attempt where status = 'SUBMITTED' and submitted_at >= ?", ts(week)),
            reports.countByStatus(TutorReport.OPEN));
    }

    private long aiCalls(Instant since) {
        return count("select count(*) from tutor_question where created_at >= ?", ts(since))
            + count("select count(*) from tutor_answer where provider is not null and created_at >= ?", ts(since));
    }

    // ---------------- Nội dung ----------------

    @Transactional(readOnly = true)
    public ContentStatus contentStatus() {
        ContentStatusTracker.LastImport last = tracker.last();
        return new ContentStatus(count("select count(*) from article"), count("select count(*) from question"),
            count("select count(*) from quiz_question"), count("select count(*) from exam"), count("select count(*) from exam_question"),
            last == null ? null : last.at(), last == null ? null : last.trigger(), last == null ? null : last.ok(),
            last == null ? null : last.summary(), last == null ? null : last.error());
    }

    /** Nạp lại nội dung (bài viết, câu hỏi, trắc nghiệm) và bài thi; ghi trạng thái và nhật ký. */
    public ContentStatus reloadContent(UUID actorId) {
        AppUser me = actor(actorId);
        Instant at = clock.instant();
        try {
            ImportReport r = importer.importAll();
            int exams = examImporter.importAll(Path.of(appProps.content().path()));
            String summary = r.articlesTotal() + " bài viết, " + r.questionsTotal() + " câu hỏi, " + r.quizzesTotal()
                + " câu trắc nghiệm, " + exams + " bài thi (" + r.millis() + " ms)";
            tracker.record(new ContentStatusTracker.LastImport(at, "Nạp lại bởi " + me.getEmail(), true, summary, null));
            auditInTx(me, AuditService.RELOAD_CONTENT, null, summary);
        } catch (RuntimeException e) {
            tracker.record(new ContentStatusTracker.LastImport(at, "Nạp lại bởi " + me.getEmail(), false, null, e.getMessage()));
            auditInTx(me, AuditService.RELOAD_CONTENT, null, "Lỗi: " + e.getMessage());
            throw ApiException.badRequest("Nạp nội dung thất bại: " + e.getMessage());
        }
        return contentStatus();
    }

    /** Ghi nhật ký ngoài giao dịch nạp nội dung (repository tự mở giao dịch riêng). */
    private void auditInTx(AppUser actor, String action, AppUser target, String detail) {
        audit.log(actor, action, target, detail);
    }

    // ---------------- Báo cáo câu hỏi AI sai ----------------

    @Transactional(readOnly = true)
    public PageResponse<ReportRow> reports(String status, int page, int size) {
        PageRequest pr = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 50));
        Page<TutorReport> p = status == null || status.isBlank() || "ALL".equalsIgnoreCase(status)
            ? reports.findAllByOrderByCreatedAtDesc(pr) : reports.findByStatusOrderByCreatedAtDesc(status.toUpperCase(Locale.ROOT), pr);
        Map<UUID, TutorQuestion> qs = tutorQuestions.findAllById(p.getContent().stream().map(TutorReport::getQuestionId).toList())
            .stream().collect(Collectors.toMap(TutorQuestion::getId, Function.identity()));
        Map<UUID, String> emails = users.findAllById(p.getContent().stream().map(TutorReport::getUserId).distinct().toList())
            .stream().collect(Collectors.toMap(AppUser::getId, AppUser::getEmail));
        List<ReportRow> rows = p.getContent().stream().map(r -> {
            TutorQuestion q = qs.get(r.getQuestionId());
            return new ReportRow(r.getId(), r.getStatus(), r.getReason(), r.getCreatedAt(), emails.get(r.getUserId()),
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
        return new AiSettingsView(s.enabled(), s.dailyLimit(), providers, primary, me.roleEnum() == Role.SUPER_ADMIN);
    }

    @Transactional
    public AiSettingsView updateAiSettings(UUID actorId, boolean enabled, int dailyLimit) {
        AppUser me = actor(actorId);
        if (me.roleEnum() != Role.SUPER_ADMIN) throw ApiException.forbidden("Chỉ Super Admin được chỉnh cấu hình AI");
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
        Page<AuditLog> p = me.roleEnum() == Role.SUPER_ADMIN
            ? auditRepo.findAllByOrderByCreatedAtDesc(pr) : auditRepo.findByActorIdOrderByCreatedAtDesc(me.getId(), pr);
        List<AuditRow> rows = p.getContent().stream().map(a -> new AuditRow(a.getId(), a.getActorEmail(), a.getActorRole(),
            a.getAction(), a.getTargetEmail(), a.getDetail(), a.getCreatedAt())).toList();
        return new PageResponse<>(rows, p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }

    // ---------------- Tiện ích ----------------

    private AppUser actor(UUID id) {
        AppUser u = users.findById(id).orElseThrow(() -> ApiException.unauthorized("Tài khoản không tồn tại"));
        if (!u.roleEnum().isStaff()) throw ApiException.forbidden("Bạn không có quyền quản trị");
        return u;
    }

    private AppUser target(UUID id) {
        return users.findById(id).orElseThrow(() -> ApiException.notFound("Không tìm thấy người dùng"));
    }

    private void requireManage(AppUser me, AppUser target) {
        if (!AdminPolicy.canManageAccount(me.roleEnum(), me.getId(), target.roleEnum(), target.getId())) {
            throw ApiException.forbidden(me.getId().equals(target.getId())
                ? "Không thể thao tác trên tài khoản của chính mình"
                : "Admin chỉ được thao tác trên tài khoản Developer");
        }
    }

    private UserRow toRow(AppUser me, AppUser u, int aiUsed) {
        return new UserRow(u.getId(), u.getEmail(), u.getDisplayName(), u.getRole(), u.isLocked(), u.getLockedReason(),
            u.getLockedAt(), u.getCreatedAt(), u.getLastLoginAt(), aiUsed,
            AdminPolicy.canManageAccount(me.roleEnum(), me.getId(), u.roleEnum(), u.getId()),
            AdminPolicy.canChangeRole(me.roleEnum(), me.getId(), u.getId()));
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
