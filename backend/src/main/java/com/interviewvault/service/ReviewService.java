package com.interviewvault.service;

import com.interviewvault.common.ApiException;
import com.interviewvault.domain.Question;
import com.interviewvault.domain.ReviewLog;
import com.interviewvault.domain.ReviewSession;
import com.interviewvault.repo.ReviewSessionRepository;
import com.interviewvault.web.dto.ReviewDtos.ReviewSessionView;
import com.interviewvault.domain.Topic;
import com.interviewvault.domain.UserQuestionProgress;
import com.interviewvault.repo.QuestionRepository;
import com.interviewvault.repo.ReviewLogRepository;
import com.interviewvault.repo.ReviewQueueRepository;
import com.interviewvault.repo.ReviewQueueRepository.DueRow;
import com.interviewvault.repo.UserQuestionProgressRepository;
import com.interviewvault.srs.Grade;
import com.interviewvault.srs.SrsState;
import com.interviewvault.srs.Mastery;
import com.interviewvault.srs.SrsScheduler;
import com.interviewvault.web.dto.ContentDtos.QuestionDetail;
import com.interviewvault.web.dto.ReviewDtos.GradePreview;
import com.interviewvault.web.dto.ReviewDtos.GradeResult;
import com.interviewvault.web.dto.ReviewDtos.ReviewCard;
import com.interviewvault.web.dto.ReviewDtos.ReviewQueue;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Hàng đợi ôn tập (SRS) và ghi nhận kết quả tự chấm. */
@Service
public class ReviewService {

    public static final String SOURCE_REVIEW = "REVIEW";
    public static final String SOURCE_MOCK = "MOCK";

    private final ReviewQueueRepository queueRepo;
    private final UserQuestionProgressRepository progressRepo;
    private final QuestionRepository questions;
    private final ReviewLogRepository logs;
    private final ContentQueryService content;
    private final Clock clock;
    private final SrsScheduler scheduler = new SrsScheduler();
    private final ReviewSessionRepository sessions;

    public ReviewService(ReviewQueueRepository queueRepo, UserQuestionProgressRepository progressRepo,
                         QuestionRepository questions, ReviewLogRepository logs,
                         ContentQueryService content, Clock clock,
                         ReviewSessionRepository sessions) {
        this.sessions = sessions;
        this.queueRepo = queueRepo;
        this.progressRepo = progressRepo;
        this.questions = questions;
        this.logs = logs;
        this.content = content;
        this.clock = clock;
    }

    /**
     * Hàng đợi: câu đến hạn ôn trước (cũ nhất trước), rồi câu mới (ưu tiên "hay gặp", cấp độ thấp trước),
     * tổng tối đa `limit`, số câu mới tối đa `newLimit`.
     */
    @Transactional(readOnly = true)
    public ReviewQueue queue(UUID userId, String topic, int limit, int newLimit) {
        String topicSlug = null;
        if (topic != null && !topic.isBlank()) {
            topicSlug = Topic.fromSlug(topic)
                .orElseThrow(() -> ApiException.badRequest("topic không hợp lệ: " + topic)).slug();
        }
        int max = Math.max(1, Math.min(limit, 50));
        int maxNew = Math.max(0, Math.min(newLimit, max));
        Instant now = clock.instant();

        long dueCount = queueRepo.countDue(userId, now, topicSlug);
        long newCount = queueRepo.countNew(userId, topicSlug);

        List<DueRow> due = queueRepo.findDue(userId, now, topicSlug, max);
        int room = Math.min(maxNew, max - due.size());
        List<Question> fresh = room > 0 ? queueRepo.findNew(userId, topicSlug, room) : List.of();

        List<Question> all = new ArrayList<>();
        due.forEach(r -> all.add(r.question()));
        all.addAll(fresh);
        List<QuestionDetail> details = content.toQuestionDetails(all, userId);

        List<ReviewCard> cards = new ArrayList<>();
        for (int i = 0; i < details.size(); i++) {
            boolean isDue = i < due.size();
            cards.add(new ReviewCard(isDue ? "DUE" : "NEW", isDue ? due.get(i).dueAt() : null, details.get(i)));
        }
        return new ReviewQueue(dueCount, newCount, cards);
    }

    private static final int SESSION_SIZE = 20;
    private static final int SESSION_NEW_LIMIT = 10;
    private static final Duration SESSION_RESUME_WINDOW = Duration.ofHours(6);

    /**
     * Bắt đầu hoặc tiếp tục phiên ôn tập: nếu có phiên chưa xong (cùng chủ đề, trong 6 giờ) thì tiếp tục
     * với các thẻ còn lại, ngược lại tạo phiên mới từ hàng đợi hiện tại.
     */
    @Transactional
    public ReviewSessionView startSession(UUID userId, String topic) {
        String topicSlug = topic == null || topic.isBlank() ? null
            : Topic.fromSlug(topic).orElseThrow(() -> ApiException.badRequest("topic không hợp lệ: " + topic)).slug();
        Instant now = clock.instant();

        ReviewSession active = sessions.findByUserIdAndFinishedAtIsNullAndUpdatedAtAfterOrderByUpdatedAtDesc(
                userId, now.minus(SESSION_RESUME_WINDOW)).stream()
            .filter(s -> Objects.equals(s.getTopic(), topicSlug)).findFirst().orElse(null);
        if (active != null) {
            int remaining = active.getTotalCards() - active.getAnswered();
            List<ReviewCard> cards = remaining > 0 ? queue(userId, topicSlug, remaining, SESSION_NEW_LIMIT).cards() : List.of();
            if (!cards.isEmpty()) {
                return view(active, cards);
            }
            active.finish(now);
            sessions.save(active);
        }

        List<ReviewCard> cards = queue(userId, topicSlug, SESSION_SIZE, SESSION_NEW_LIMIT).cards();
        if (cards.isEmpty()) {
            return new ReviewSessionView(null, 0, 0, 0, 0, 0, 0, List.of());
        }
        ReviewSession created = sessions.save(new ReviewSession(userId, topicSlug, cards.size(), now));
        return view(created, cards);
    }

    private static ReviewSessionView view(ReviewSession s, List<ReviewCard> cards) {
        return new ReviewSessionView(s.getId(), s.getTotalCards(), s.getAnswered(), s.getForgot(), s.getHard(),
            s.getGood(), s.getEasy(), cards);
    }

    /** Chấm thẻ trong một phiên: ghi kết quả SRS rồi cập nhật tiến độ phiên (phải là phiên của chính người dùng). */
    @Transactional
    public GradeResult grade(UUID userId, String questionId, Grade grade, Integer durationSeconds, String source, UUID sessionId) {
        GradeResult result = grade(userId, questionId, grade, durationSeconds, source);
        if (sessionId != null) {
            ReviewSession s = sessions.findById(sessionId).filter(x -> x.getUserId().equals(userId))
                .orElseThrow(() -> ApiException.notFound("Không tìm thấy phiên ôn tập"));
            s.record(grade, clock.instant());
            sessions.save(s);
        }
        return result;
    }

    /** Xem trước lịch ôn cho 4 mức chấm, dựa trên trạng thái SRS hiện tại (hoặc trạng thái ban đầu nếu chưa ôn). */
    @Transactional(readOnly = true)
    public GradePreview preview(UUID userId, String questionId) {
        if (!questions.existsById(questionId)) {
            throw ApiException.notFound("Không tìm thấy câu hỏi");
        }
        Instant now = clock.instant();
        SrsState state = progressRepo.findByUserIdAndQuestionId(userId, questionId)
            .map(UserQuestionProgress::toState).orElseGet(SrsState::initial);
        return new GradePreview(
            secondsUntil(state, Grade.FORGOT, now), secondsUntil(state, Grade.HARD, now),
            secondsUntil(state, Grade.GOOD, now), secondsUntil(state, Grade.EASY, now));
    }

    private long secondsUntil(SrsState state, Grade grade, Instant now) {
        return Math.max(0, scheduler.next(state, grade, now).dueAt().getEpochSecond() - now.getEpochSecond());
    }

    @Transactional
    public GradeResult grade(UUID userId, String questionId, Grade grade, Integer durationSeconds, String source) {
        if (!questions.existsById(questionId)) {
            throw ApiException.notFound("Không tìm thấy câu hỏi");
        }
        Instant now = clock.instant();
        UserQuestionProgress progress = progressRepo.findByUserIdAndQuestionId(userId, questionId)
            .orElseGet(() -> new UserQuestionProgress(userId, questionId, now));

        SrsScheduler.Schedule schedule = scheduler.next(progress.toState(), grade, now);
        progress.apply(schedule, grade, now);
        progressRepo.save(progress);
        logs.save(new ReviewLog(userId, questionId, grade.value(), durationSeconds, source, now));

        int interval = schedule.state().intervalDays();
        return new GradeResult(questionId, schedule.dueAt(), interval, Mastery.of(interval).name());
    }
}
