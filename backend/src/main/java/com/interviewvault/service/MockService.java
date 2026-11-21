package com.interviewvault.service;

import com.interviewvault.common.ApiException;
import com.interviewvault.domain.Level;
import com.interviewvault.domain.MockSession;
import com.interviewvault.domain.MockSessionItem;
import com.interviewvault.domain.Question;
import com.interviewvault.domain.Topic;
import com.interviewvault.repo.MockSessionItemRepository;
import com.interviewvault.repo.MockSessionRepository;
import com.interviewvault.repo.QuestionRepository;
import com.interviewvault.srs.Grade;
import com.interviewvault.web.dto.ContentDtos.QuestionDetail;
import com.interviewvault.web.dto.MockDtos.AnswerRequest;
import com.interviewvault.web.dto.MockDtos.CreateMockRequest;
import com.interviewvault.web.dto.MockDtos.MockItem;
import com.interviewvault.web.dto.MockDtos.MockResult;
import com.interviewvault.web.dto.MockDtos.MockSessionSummary;
import com.interviewvault.web.dto.MockDtos.MockSessionView;
import com.interviewvault.web.dto.MockDtos.TopicScore;
import com.interviewvault.web.dto.MockDtos.WeakQuestion;
import com.interviewvault.web.dto.ReviewDtos.GradeResult;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mock interview: chọn ngẫu nhiên N câu theo bộ lọc, người dùng tự chấm từng câu (Quên/Mơ hồ/Nhớ/Thành thạo),
 * kết thúc nhận điểm tổng và theo chủ đề. Mỗi câu trả lời cũng cập nhật lịch ôn SRS.
 */
@Service
public class MockService {

    private static final int DEFAULT_COUNT = 10;

    private final MockSessionRepository sessions;
    private final MockSessionItemRepository items;
    private final QuestionRepository questions;
    private final ContentQueryService content;
    private final ReviewService reviews;
    private final Clock clock;

    public MockService(MockSessionRepository sessions, MockSessionItemRepository items, QuestionRepository questions,
                       ContentQueryService content, ReviewService reviews, Clock clock) {
        this.sessions = sessions;
        this.items = items;
        this.questions = questions;
        this.content = content;
        this.reviews = reviews;
        this.clock = clock;
    }

    @Transactional
    public MockSessionView create(UUID userId, CreateMockRequest req) {
        String topic = blankToNull(req.topic());
        String level = blankToNull(req.level());
        if (topic != null) {
            topic = Topic.fromSlug(topic).orElseThrow(() -> ApiException.badRequest("topic không hợp lệ")).slug();
        }
        if (level != null) {
            level = Level.fromSlug(level).orElseThrow(() -> ApiException.badRequest("level không hợp lệ")).slug();
        }
        boolean frequentOnly = Boolean.TRUE.equals(req.frequentOnly());
        int count = req.count() == null ? DEFAULT_COUNT : req.count();

        List<String> ids = new ArrayList<>(questions.findIdsForMock(
            topic == null ? "" : topic, level == null ? "" : level, frequentOnly));
        if (ids.isEmpty()) {
            throw ApiException.badRequest("Không có câu hỏi phù hợp với bộ lọc");
        }
        Collections.shuffle(ids, ThreadLocalRandom.current());
        List<String> picked = ids.subList(0, Math.min(count, ids.size()));

        Instant now = clock.instant();
        MockSession session = sessions.save(new MockSession(userId, topic, level, frequentOnly, picked.size(), now));
        List<MockSessionItem> saved = new ArrayList<>();
        for (int i = 0; i < picked.size(); i++) {
            saved.add(new MockSessionItem(session.getId(), i + 1, picked.get(i)));
        }
        items.saveAll(saved);
        return view(session, saved, userId);
    }

    @Transactional(readOnly = true)
    public MockSessionView get(UUID userId, UUID sessionId) {
        MockSession session = load(userId, sessionId);
        return view(session, items.findBySessionIdOrderBySeqAsc(sessionId), userId);
    }

    @Transactional
    public GradeResult answer(UUID userId, UUID sessionId, AnswerRequest req) {
        MockSession session = load(userId, sessionId);
        if (session.isFinished()) {
            throw ApiException.conflict("Phiên mock đã kết thúc");
        }
        MockSessionItem item = items.findBySessionIdAndQuestionId(sessionId, req.questionId())
            .orElseThrow(() -> ApiException.notFound("Câu hỏi không thuộc phiên này"));
        if (item.getGrade() != null) {
            throw ApiException.conflict("Câu hỏi này đã được chấm");
        }
        item.answer(req.grade().value(), req.durationSeconds(), clock.instant());
        items.save(item);
        return reviews.grade(userId, req.questionId(), req.grade(), req.durationSeconds(), ReviewService.SOURCE_MOCK);
    }

    @Transactional
    public MockResult finish(UUID userId, UUID sessionId) {
        MockSession session = load(userId, sessionId);
        if (!session.isFinished()) {
            session.finish(clock.instant());
            sessions.save(session);
        }
        return result(session, items.findBySessionIdOrderBySeqAsc(sessionId));
    }

    @Transactional(readOnly = true)
    public List<MockSessionSummary> history(UUID userId, int limit) {
        List<MockSession> list = sessions.findByUserIdOrderByStartedAtDesc(userId,
            PageRequest.of(0, Math.max(1, Math.min(limit, 50))));
        if (list.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<MockSessionItem>> bySession = items
            .findBySessionIdInOrderBySeqAsc(list.stream().map(MockSession::getId).toList()).stream()
            .collect(Collectors.groupingBy(MockSessionItem::getSessionId));

        List<MockSessionSummary> out = new ArrayList<>();
        for (MockSession s : list) {
            List<MockSessionItem> its = bySession.getOrDefault(s.getId(), List.of());
            int answered = (int) its.stream().filter(i -> i.getGrade() != null).count();
            Integer score = s.isFinished()
                ? MockScoring.scorePercent(its.stream().map(MockSessionItem::getGrade).toList()) : null;
            out.add(new MockSessionSummary(s.getId(), s.getStatus(), s.getTopic(), s.getLevel(),
                s.getTotalQuestions(), answered, score, s.getStartedAt(), s.getFinishedAt()));
        }
        return out;
    }

    // ------------------------------------------------------------- internals

    private MockSession load(UUID userId, UUID sessionId) {
        return sessions.findByIdAndUserId(sessionId, userId)
            .orElseThrow(() -> ApiException.notFound("Không tìm thấy phiên mock"));
    }

    private MockSessionView view(MockSession s, List<MockSessionItem> its, UUID userId) {
        Map<String, QuestionDetail> details = detailsById(its, userId);
        List<MockItem> out = new ArrayList<>();
        int answered = 0;
        for (MockSessionItem i : its) {
            QuestionDetail d = details.get(i.getQuestionId());
            if (i.getGrade() != null) {
                answered++;
            }
            if (d != null) { // câu hỏi đã bị xoá khỏi nội dung thì bỏ qua
                out.add(new MockItem(i.getSeq(), d, i.getGrade() == null ? null : Grade.fromValue(i.getGrade()),
                    i.getDurationSeconds()));
            }
        }
        return new MockSessionView(s.getId(), s.getStatus(), s.getTopic(), s.getLevel(), s.isFrequentOnly(),
            s.getTotalQuestions(), answered, s.getStartedAt(), s.getFinishedAt(), out);
    }

    private Map<String, QuestionDetail> detailsById(List<MockSessionItem> its, UUID userId) {
        List<String> ids = its.stream().map(MockSessionItem::getQuestionId).toList();
        Map<String, Question> byId = questions.findByIdIn(ids).stream()
            .collect(Collectors.toMap(Question::getId, q -> q));
        List<Question> ordered = ids.stream().map(byId::get).filter(java.util.Objects::nonNull).toList();
        Map<String, QuestionDetail> out = new HashMap<>();
        for (QuestionDetail d : content.toQuestionDetails(ordered, userId)) {
            out.put(d.id(), d);
        }
        return out;
    }

    private MockResult result(MockSession s, List<MockSessionItem> its) {
        Map<String, Question> byId = questions.findByIdIn(its.stream().map(MockSessionItem::getQuestionId).toList())
            .stream().collect(Collectors.toMap(Question::getId, q -> q));

        List<Integer> allGrades = its.stream().map(MockSessionItem::getGrade).toList();
        int answered = (int) allGrades.stream().filter(g -> g != null).count();
        double avgSeconds = its.stream().map(MockSessionItem::getDurationSeconds)
            .filter(d -> d != null).mapToInt(Integer::intValue).average().orElse(0);

        Map<String, List<Integer>> gradesByTopic = new LinkedHashMap<>();
        List<WeakQuestion> weak = new ArrayList<>();
        for (MockSessionItem i : its) {
            Question q = byId.get(i.getQuestionId());
            if (q == null) {
                continue;
            }
            gradesByTopic.computeIfAbsent(q.getTopic(), k -> new ArrayList<>()).add(i.getGrade());
            if (i.getGrade() != null && i.getGrade() <= Grade.HARD.value()) {
                weak.add(new WeakQuestion(q.getId(), q.getTitle(), q.getTopic(), Grade.fromValue(i.getGrade())));
            }
        }
        List<TopicScore> byTopic = new ArrayList<>();
        gradesByTopic.forEach((topic, grades) -> {
            String name = Topic.fromSlug(topic).map(Topic::displayName).orElse(topic);
            int answeredInTopic = (int) grades.stream().filter(g -> g != null).count();
            byTopic.add(new TopicScore(topic, name, answeredInTopic, MockScoring.scorePercent(grades)));
        });

        return new MockResult(s.getId(), s.getTotalQuestions(), answered, MockScoring.scorePercent(allGrades),
            Math.round(avgSeconds * 10) / 10.0, byTopic, weak, s.getFinishedAt());
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
