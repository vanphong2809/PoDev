package com.interviewvault.activity;

import com.interviewvault.common.ApiException;
import com.interviewvault.common.PageResponse;
import com.interviewvault.domain.AppUser;
import com.interviewvault.domain.Level;
import com.interviewvault.domain.Topic;
import com.interviewvault.repo.UserRepository;
import com.interviewvault.security.RolePermissions;
import com.interviewvault.admin.AdminPolicy;
import com.interviewvault.service.DashboardService;
import com.interviewvault.service.MockScoring;
import com.interviewvault.service.ProgressService;
import com.interviewvault.web.dto.ActivityDtos.ActivityItem;
import com.interviewvault.web.dto.ActivityDtos.DayStudy;
import com.interviewvault.web.dto.ActivityDtos.LastResult;
import com.interviewvault.web.dto.ActivityDtos.UserOverview;
import com.interviewvault.web.dto.UserDtos.DayActivity;
import com.interviewvault.web.dto.UserDtos.ProgressSummary;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Trang Hoạt động của một người dùng trong khu Quản trị (docs/USER_ACTIVITY_PLAN.md): số liệu như trang chủ của họ
 * và nhật ký hoạt động học 90 ngày, ghép từ 8 nguồn. Chỉ đọc; không ghi Nhật ký quản trị khi xem (Q3).
 */
@Service
public class UserActivityService {

    public static final Duration WINDOW = Duration.ofDays(90);
    public static final Set<String> TYPES = Set.of("REVIEW", "ARTICLE", "EXAM", "MOCK", "TUTOR", "QUIZ", "LOGIN");
    private static final ZoneId ZONE = ZoneId.of(ProgressService.DEFAULT_TIMEZONE);

    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final RolePermissions rolePerms;
    private final DashboardService dashboard;
    private final ProgressService progress;
    private final Clock clock;

    public UserActivityService(JdbcTemplate jdbc, UserRepository users, RolePermissions rolePerms,
                               DashboardService dashboard, ProgressService progress, Clock clock) {
        this.jdbc = jdbc;
        this.users = users;
        this.rolePerms = rolePerms;
        this.dashboard = dashboard;
        this.progress = progress;
        this.clock = clock;
    }

    /** Người đang xem có được xem hoạt động của {@code target} không (quyền đã kiểm tra ở endpoint). */
    public boolean canView(AppUser actor, AppUser target) {
        return AdminPolicy.canViewActivity(actor.getRole(), rolePerms.of(actor.getRole()), actor.getId(),
            target.getRole(), rolePerms.of(target.getRole()), target.getId());
    }

    /** Như {@link #canView(AppUser, AppUser)} nhưng theo id; người không tồn tại → false. */
    @Transactional(readOnly = true)
    public boolean canView(UUID actorId, UUID targetId) {
        AppUser actor = users.findById(actorId).orElse(null);
        AppUser target = users.findById(targetId).orElse(null);
        return actor != null && target != null && canView(actor, target);
    }

    // ---------------------------------------------------------------- tổng quan

    @Transactional(readOnly = true)
    public UserOverview overview(UUID actorId, UUID targetId) {
        AppUser target = requireView(actorId, targetId);
        String tz = ZONE.getId();
        ProgressSummary summary = progress.summary(target.getId(), tz);
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        Map<LocalDate, Long> seconds = new HashMap<>();
        jdbc.query("select day, seconds from study_time where user_id = ? and day >= ?",
            rs -> { seconds.put(rs.getDate(1).toLocalDate(), rs.getLong(2)); }, target.getId(), java.sql.Date.valueOf(today.minusDays(13)));
        Map<LocalDate, Long> reviews = new HashMap<>();
        for (DayActivity d : summary.last14Days()) reviews.put(d.date(), d.reviews());
        List<DayStudy> days = new ArrayList<>();
        for (int i = 13; i >= 0; i--) {
            LocalDate d = today.minusDays(i);
            days.add(new DayStudy(d, seconds.getOrDefault(d, 0L), reviews.getOrDefault(d, 0L)));
        }
        Instant since = clock.instant().minus(WINDOW);
        List<ActivityItem> exams = exams(target.getId(), since, 1);
        List<ActivityItem> mocks = mocks(target.getId(), since, 1);
        return new UserOverview(dashboard.dashboard(target.getId(), tz), summary, days,
            exams.isEmpty() ? null : last(exams.get(0)), mocks.isEmpty() ? null : last(mocks.get(0)));
    }

    private static LastResult last(ActivityItem i) {
        return new LastResult(i.title(), i.result(), i.at());
    }

    // ---------------------------------------------------------------- nhật ký

    @Transactional(readOnly = true)
    public PageResponse<ActivityItem> activity(UUID actorId, UUID targetId, String type, int page, int size) {
        AppUser target = requireView(actorId, targetId);
        String t = type == null || type.isBlank() || "ALL".equalsIgnoreCase(type) ? null : type.strip().toUpperCase(Locale.ROOT);
        if (t != null && !TYPES.contains(t)) throw ApiException.badRequest("Loại hoạt động không hợp lệ");
        UUID id = target.getId();
        Instant since = clock.instant().minus(WINDOW);
        List<ActivityItem> all = new ArrayList<>();
        if (t == null || t.equals("REVIEW")) { all.addAll(reviewSessions(id, since)); all.addAll(looseReviews(id, since)); }
        if (t == null || t.equals("ARTICLE")) all.addAll(articles(id, since));
        if (t == null || t.equals("EXAM")) all.addAll(exams(id, since, Integer.MAX_VALUE));
        if (t == null || t.equals("MOCK")) all.addAll(mocks(id, since, Integer.MAX_VALUE));
        if (t == null || t.equals("TUTOR")) all.addAll(tutor(id, since));
        if (t == null || t.equals("QUIZ")) all.addAll(quizzes(id, since));
        if (t == null || t.equals("LOGIN")) all.addAll(logins(id, since));
        return paginate(all, page, size);
    }

    /** Mới nhất trước, rồi cắt trang. */
    static PageResponse<ActivityItem> paginate(List<ActivityItem> items, int page, int size) {
        int s = Math.min(Math.max(size, 1), 100);
        int p = Math.max(page, 0);
        List<ActivityItem> sorted = new ArrayList<>(items);
        sorted.sort(Comparator.comparing(ActivityItem::at).reversed());
        int from = Math.min(p * s, sorted.size());
        int to = Math.min(from + s, sorted.size());
        int pages = (int) Math.ceil(sorted.size() / (double) s);
        return new PageResponse<>(sorted.subList(from, to), p, s, sorted.size(), pages);
    }

    private List<ActivityItem> reviewSessions(UUID id, Instant since) {
        return jdbc.query("""
                select topic, total_cards, answered, forgot, hard, good, easy, started_at, coalesce(finished_at, updated_at)
                from review_session where user_id = ? and started_at >= ? and answered > 0""",
            (rs, i) -> new ActivityItem("REVIEW", ts(rs.getTimestamp(8)),
                "Phiên ôn tập: " + topicOrAll(rs.getString(1)) + " (" + rs.getInt(3) + "/" + rs.getInt(2) + " thẻ, "
                    + minutes(rs.getTimestamp(8), rs.getTimestamp(9)) + ")",
                grades(rs.getInt(4), rs.getInt(5), rs.getInt(6), rs.getInt(7))),
            id, Timestamp.from(since));
    }

    /** Tự chấm ngoài phiên ôn tập (ví dụ ở trang câu hỏi): gom theo ngày. */
    private List<ActivityItem> looseReviews(UUID id, Instant since) {
        Map<LocalDate, int[]> byDay = new TreeMap<>();
        Map<LocalDate, Instant> lastAt = new HashMap<>();
        jdbc.query("""
                select rl.reviewed_at, rl.grade from review_log rl
                where rl.user_id = ? and rl.source = 'REVIEW' and rl.reviewed_at >= ?
                  and not exists (select 1 from review_session s where s.user_id = rl.user_id
                                  and rl.reviewed_at between s.started_at and coalesce(s.finished_at, s.updated_at) + interval '1 minute')""",
            rs -> {
                Instant at = ts(rs.getTimestamp(1));
                LocalDate day = LocalDate.ofInstant(at, ZONE);
                int g = Math.max(0, Math.min(3, rs.getInt(2)));
                byDay.computeIfAbsent(day, k -> new int[4])[g]++;
                lastAt.merge(day, at, (a, b) -> a.isAfter(b) ? a : b);
            }, id, Timestamp.from(since));
        List<ActivityItem> out = new ArrayList<>();
        byDay.forEach((day, g) -> out.add(new ActivityItem("REVIEW", lastAt.get(day),
            "Tự chấm " + (g[0] + g[1] + g[2] + g[3]) + " câu ngoài phiên ôn tập", grades(g[0], g[1], g[2], g[3]))));
        return out;
    }

    private List<ActivityItem> articles(UUID id, Instant since) {
        List<ActivityItem> out = new ArrayList<>(jdbc.query("""
                select a.title, ar.first_read_at from article_read ar join article a on a.id = ar.article_id
                where ar.user_id = ? and ar.first_read_at >= ?""",
            (rs, i) -> new ActivityItem("ARTICLE", ts(rs.getTimestamp(2)), rs.getString(1), "Đã đọc xong"),
            id, Timestamp.from(since)));
        out.addAll(jdbc.query("""
                select a.title, ap.percent, ap.updated_at from article_progress ap join article a on a.id = ap.article_id
                where ap.user_id = ? and ap.updated_at >= ? and ap.percent < 100
                  and not exists (select 1 from article_read ar where ar.user_id = ap.user_id and ar.article_id = ap.article_id)""",
            (rs, i) -> new ActivityItem("ARTICLE", ts(rs.getTimestamp(3)), rs.getString(1), "Đọc tới " + rs.getInt(2) + "%"),
            id, Timestamp.from(since)));
        return out;
    }

    private List<ActivityItem> exams(UUID id, Instant since, int limit) {
        return jdbc.query("""
                select e.title, x.correct_count, x.total_questions, x.duration_seconds, x.passed, x.submitted_at
                from exam_attempt x join exam e on e.id = x.exam_id
                where x.user_id = ? and x.status = 'SUBMITTED' and x.submitted_at >= ?
                order by x.submitted_at desc limit ?""",
            (rs, i) -> {
                Integer dur = (Integer) rs.getObject(4);
                Boolean passed = (Boolean) rs.getObject(5);
                String result = rs.getInt(2) + "/" + rs.getInt(3) + " câu đúng"
                    + (dur == null ? "" : " · " + minutesOf(dur))
                    + (passed == null ? "" : passed ? " · Đạt" : " · Chưa đạt");
                return new ActivityItem("EXAM", ts(rs.getTimestamp(6)), rs.getString(1), result);
            }, id, Timestamp.from(since), limit);
    }

    private List<ActivityItem> mocks(UUID id, Instant since, int limit) {
        return jdbc.query("""
                select m.topic, m.total_questions, m.started_at, m.finished_at,
                       (select coalesce(sum(coalesce(i.grade, 0)), 0) from mock_session_item i where i.session_id = m.id)
                from mock_session m
                where m.user_id = ? and m.finished_at is not null and m.finished_at >= ?
                order by m.finished_at desc limit ?""",
            (rs, i) -> {
                int total = rs.getInt(2);
                int score = total == 0 ? 0 : (int) Math.round(rs.getLong(5) * 100.0 / (MockScoring.MAX_GRADE * total));
                return new ActivityItem("MOCK", ts(rs.getTimestamp(4)),
                    "Phỏng vấn thử: " + topicOrAll(rs.getString(1)) + ", " + total + " câu",
                    score + "% · " + minutes(rs.getTimestamp(3), rs.getTimestamp(4)));
            }, id, Timestamp.from(since), limit);
    }

    private List<ActivityItem> tutor(UUID id, Instant since) {
        return jdbc.query("""
                select s.started_at, s.question_count, s.passed_count,
                       (select string_agg(distinct q.topic, ',') from tutor_question q where q.session_id = s.id),
                       (select count(*) from tutor_question q where q.session_id = s.id)
                     + (select count(*) from tutor_answer a join tutor_question q on q.id = a.question_id
                        where q.session_id = s.id and a.provider is not null)
                from tutor_session s where s.user_id = ? and s.started_at >= ? and s.question_count > 0""",
            (rs, i) -> new ActivityItem("TUTOR", ts(rs.getTimestamp(1)),
                "Buổi luyện tự luận: " + rs.getInt(2) + " câu" + topicList(rs.getString(4)),
                "Đạt " + rs.getInt(3) + "/" + rs.getInt(2) + " · " + rs.getLong(5) + " lượt AI"),
            id, Timestamp.from(since));
    }

    private List<ActivityItem> quizzes(UUID id, Instant since) {
        return jdbc.query("""
                select topic, level, total, correct, duration_seconds, finished_at from quiz_attempt
                where user_id = ? and finished_at >= ?""",
            (rs, i) -> {
                int total = rs.getInt(3);
                int correct = rs.getInt(4);
                Integer dur = (Integer) rs.getObject(5);
                String level = Level.fromSlug(rs.getString(2)).map(Level::displayName).orElse(null);
                return new ActivityItem("QUIZ", ts(rs.getTimestamp(6)),
                    "Trắc nghiệm " + topicName(rs.getString(1)) + (level == null ? "" : " (" + level + ")") + ", " + total + " câu",
                    correct + "/" + total + " câu đúng · " + Math.round(correct * 100.0 / total) + "%"
                        + (dur == null ? "" : " · " + minutesOf(dur)));
            }, id, Timestamp.from(since));
    }

    private List<ActivityItem> logins(UUID id, Instant since) {
        return jdbc.query("select at, client, user_agent from login_event where user_id = ? and at >= ?",
            (rs, i) -> new ActivityItem("LOGIN", ts(rs.getTimestamp(1)),
                "mobile".equals(rs.getString(2)) ? "Đăng nhập trên ứng dụng di động" : "Đăng nhập trên web",
                LoginHistory.summarize(rs.getString(3))),
            id, Timestamp.from(since));
    }

    // ---------------------------------------------------------------- tiện ích

    private AppUser requireView(UUID actorId, UUID targetId) {
        AppUser actor = users.findById(actorId).orElseThrow(() -> ApiException.unauthorized("Tài khoản không tồn tại"));
        AppUser target = users.findById(targetId).orElseThrow(() -> ApiException.notFound("Không tìm thấy người dùng"));
        if (!AdminPolicy.canSeeRole(actor.getRole(), target.getRole())) {
            throw ApiException.notFound("Không tìm thấy người dùng");
        }
        if (!canView(actor, target)) {
            throw ApiException.forbidden(RolePermissions.SUPER_ADMIN.equals(target.getRole())
                ? "Không xem được hoạt động của Super Admin" : "Bạn không thể xem hoạt động của tài khoản có quyền cao hơn mình");
        }
        return target;
    }

    static String grades(int forgot, int hard, int good, int easy) {
        return "Quên " + forgot + " · Mơ hồ " + hard + " · Nhớ " + good + " · Thành thạo " + easy;
    }

    static String minutesOf(long seconds) {
        long m = Math.max(1, Math.round(seconds / 60.0));
        return m + " phút";
    }

    private static String minutes(Timestamp from, Timestamp to) {
        if (from == null || to == null) return "không rõ thời lượng";
        return minutesOf(Math.max(0, Duration.between(from.toInstant(), to.toInstant()).toSeconds()));
    }

    private static String topicName(String slug) {
        return Topic.fromSlug(slug).map(Topic::displayName).orElse(slug == null ? "" : slug);
    }

    private static String topicOrAll(String slug) {
        return slug == null || slug.isBlank() ? "mọi chủ đề" : topicName(slug);
    }

    private static String topicList(String csv) {
        if (csv == null || csv.isBlank()) return "";
        List<String> names = new ArrayList<>();
        for (String s : csv.split(",")) names.add(topicName(s.strip()));
        return " (" + String.join(", ", names) + ")";
    }

    private static Instant ts(Timestamp t) {
        return t == null ? Instant.EPOCH : t.toInstant();
    }
}
