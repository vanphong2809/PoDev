package com.interviewvault.service;

import com.interviewvault.common.ApiException;
import com.interviewvault.domain.Exam;
import com.interviewvault.domain.ExamAttempt;
import com.interviewvault.domain.ExamQuestion;
import com.interviewvault.repo.ExamAttemptRepository;
import com.interviewvault.repo.ExamQuestionRepository;
import com.interviewvault.repo.ExamRepository;
import com.interviewvault.web.dto.ExamDtos.AttemptHistoryItem;
import com.interviewvault.web.dto.ExamDtos.ExamAttemptView;
import com.interviewvault.web.dto.ExamDtos.ExamQuestionView;
import com.interviewvault.web.dto.ExamDtos.ExamResult;
import com.interviewvault.web.dto.ExamDtos.ExamReviewItem;
import com.interviewvault.web.dto.ExamDtos.ExamSummary;
import java.time.Clock;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Danh sách bài thi, làm bài, chấm điểm theo {@link ExamGrader} và ghi nhận kết quả. */
@Service
public class ExamService {

    private final ExamRepository exams;
    private final ExamQuestionRepository questions;
    private final ExamAttemptRepository attempts;
    private final Clock clock;

    public ExamService(ExamRepository exams, ExamQuestionRepository questions, ExamAttemptRepository attempts, Clock clock) {
        this.exams = exams;
        this.questions = questions;
        this.attempts = attempts;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<ExamSummary> list(UUID userId) {
        Map<String, List<ExamAttempt>> byExam = attempts.findByUserIdAndStatus(userId, ExamAttempt.SUBMITTED).stream()
            .collect(Collectors.groupingBy(ExamAttempt::getExamId));
        return exams.findAllByOrderByIdAsc().stream().map(e -> {
            List<ExamAttempt> done = byExam.getOrDefault(e.getId(), List.of());
            Integer best = done.stream().map(ExamAttempt::getCorrectCount).max(Integer::compare).orElse(null);
            boolean passed = done.stream().anyMatch(a -> Boolean.TRUE.equals(a.getPassed()));
            UUID inProgress = attempts.findFirstByUserIdAndExamIdAndStatusOrderByStartedAtDesc(userId, e.getId(), ExamAttempt.IN_PROGRESS)
                .map(ExamAttempt::getId).orElse(null);
            return new ExamSummary(e.getId(), e.getTitle(), e.getDescription(), e.getQuestionCount(), done.size(), best, passed, inProgress);
        }).toList();
    }

    /** Bắt đầu làm bài; nếu đang có lượt làm dở của đề này thì tiếp tục lượt đó. */
    @Transactional
    public ExamAttemptView start(UUID userId, String examId) {
        Exam exam = exams.findById(examId).orElseThrow(() -> ApiException.notFound("Không tìm thấy bài thi"));
        List<ExamQuestion> qs = questions.findByExamIdOrderBySeqAsc(examId);
        ExamAttempt attempt = attempts.findFirstByUserIdAndExamIdAndStatusOrderByStartedAtDesc(userId, examId, ExamAttempt.IN_PROGRESS)
            .orElseGet(() -> attempts.save(new ExamAttempt(userId, examId, qs.size(), clock.instant())));
        return view(exam, attempt, qs);
    }

    @Transactional(readOnly = true)
    public ExamAttemptView attempt(UUID userId, UUID attemptId) {
        ExamAttempt a = owned(userId, attemptId);
        if (a.isSubmitted()) {
            throw ApiException.conflict("Bài thi đã nộp");
        }
        Exam exam = exams.findById(a.getExamId()).orElseThrow(() -> ApiException.notFound("Không tìm thấy bài thi"));
        return view(exam, a, questions.findByExamIdOrderBySeqAsc(a.getExamId()));
    }

    /** Lưu tạm câu trả lời để làm tiếp sau khi tải lại trang. */
    @Transactional
    public void saveAnswers(UUID userId, UUID attemptId, Map<String, List<Integer>> answers) {
        ExamAttempt a = owned(userId, attemptId);
        if (a.isSubmitted()) {
            throw ApiException.conflict("Bài thi đã nộp");
        }
        a.saveAnswers(sanitize(answers, questions.findByExamIdOrderBySeqAsc(a.getExamId())));
    }

    @Transactional
    public ExamResult submit(UUID userId, UUID attemptId, Map<String, List<Integer>> answers) {
        ExamAttempt a = owned(userId, attemptId);
        List<ExamQuestion> qs = questions.findByExamIdOrderBySeqAsc(a.getExamId());
        if (!a.isSubmitted()) {
            Map<String, List<Integer>> clean = sanitize(answers, qs);
            ExamGrader.Result r = ExamGrader.grade(items(qs), clean);
            a.submit(clean, r.correct(), r.passed(), r.failedMustKnow(), clock.instant());
        }
        return result(a, qs);
    }

    @Transactional(readOnly = true)
    public ExamResult result(UUID userId, UUID attemptId) {
        ExamAttempt a = owned(userId, attemptId);
        if (!a.isSubmitted()) {
            throw ApiException.conflict("Bài thi chưa nộp");
        }
        return result(a, questions.findByExamIdOrderBySeqAsc(a.getExamId()));
    }

    @Transactional(readOnly = true)
    public List<AttemptHistoryItem> history(UUID userId, int limit) {
        Map<String, String> titles = exams.findAll().stream().collect(Collectors.toMap(Exam::getId, Exam::getTitle));
        return attempts.findByUserIdAndStatusOrderBySubmittedAtDesc(userId, ExamAttempt.SUBMITTED).stream()
            .limit(Math.max(1, Math.min(limit, 100)))
            .map(a -> new AttemptHistoryItem(a.getId(), a.getExamId(), titles.getOrDefault(a.getExamId(), a.getExamId()),
                a.getSubmittedAt(), a.getCorrectCount(), a.getTotalQuestions(), Boolean.TRUE.equals(a.getPassed()),
                Boolean.TRUE.equals(a.getFailedMustKnow()), a.getDurationSeconds()))
            .toList();
    }

    // ---------------------------------------------------------------- nội bộ

    private ExamAttempt owned(UUID userId, UUID attemptId) {
        return attempts.findById(attemptId).filter(a -> a.getUserId().equals(userId))
            .orElseThrow(() -> ApiException.notFound("Không tìm thấy lượt làm bài"));
    }

    private static List<ExamGrader.Item> items(List<ExamQuestion> qs) {
        return qs.stream().map(q -> new ExamGrader.Item(q.getId(), q.getAnswers(), q.isMustKnow())).toList();
    }

    /** Chỉ giữ câu trả lời của câu hỏi thuộc đề, chỉ số 0–3, không lặp. */
    private static Map<String, List<Integer>> sanitize(Map<String, List<Integer>> in, List<ExamQuestion> qs) {
        Map<String, List<Integer>> out = new HashMap<>();
        for (ExamQuestion q : qs) {
            List<Integer> sel = in == null ? null : in.get(q.getId());
            if (sel != null) {
                List<Integer> clean = sel.stream().filter(i -> i != null && i >= 0 && i < q.getOptions().size()).distinct().sorted().toList();
                if (!clean.isEmpty()) {
                    out.put(q.getId(), clean);
                }
            }
        }
        return out;
    }

    private ExamAttemptView view(Exam exam, ExamAttempt a, List<ExamQuestion> qs) {
        List<ExamQuestionView> views = qs.stream().map(q -> new ExamQuestionView(q.getId(), q.getSeq(), q.getTopic(), q.getLevel(),
            q.getKind(), q.getQuestionMd(), q.getOptions())).toList();
        int must = (int) qs.stream().filter(ExamQuestion::isMustKnow).count();
        return new ExamAttemptView(a.getId(), exam.getId(), exam.getTitle(), a.getStartedAt(), qs.size(),
            ExamGrader.PASS_MIN_CORRECT, must, views, a.getAnswers());
    }

    private ExamResult result(ExamAttempt a, List<ExamQuestion> qs) {
        Exam exam = exams.findById(a.getExamId()).orElseThrow(() -> ApiException.notFound("Không tìm thấy bài thi"));
        ExamGrader.Result r = ExamGrader.grade(items(qs), a.getAnswers());
        List<ExamReviewItem> review = qs.stream().sorted(Comparator.comparingInt(ExamQuestion::getSeq)).map(q -> {
            List<Integer> sel = a.getAnswers().getOrDefault(q.getId(), List.of());
            return new ExamReviewItem(q.getId(), q.getSeq(), q.getTopic(), q.getLevel(), q.getKind(), q.getQuestionMd(), q.getOptions(),
                sel, q.getAnswers(), ExamGrader.isCorrect(q.getAnswers(), sel), q.isMustKnow(), q.getExplanationMd());
        }).toList();
        return new ExamResult(a.getId(), exam.getId(), exam.getTitle(), r.correct(), r.total(), ExamGrader.PASS_MIN_CORRECT,
            Boolean.TRUE.equals(a.getPassed()), Boolean.TRUE.equals(a.getFailedMustKnow()), r.mustKnowTotal(), r.mustKnowWrong(),
            a.getDurationSeconds() == null ? 0 : a.getDurationSeconds(), a.getSubmittedAt(), review);
    }
}
