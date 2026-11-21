package com.interviewvault.tutor;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * MOCK: AI giả để chạy thử luồng trên máy dev khi chưa có khoá API (bật bằng TUTOR_AI_STUB=true).
 * Không bao giờ bật ở production. Xem docs/MOCK_DATA.md.
 * Chấm: câu trả lời chứa "đúng" → CORRECT; chứa "một phần" → PARTIAL; còn lại → INCORRECT.
 */
public class StubTutorAi implements TutorAi {

    private final AtomicInteger counter = new AtomicInteger();

    @Override
    public AiResult<GeneratedQuestion> generateQuestion(QuestionRequest r) {
        int n = counter.incrementAndGet();
        QuestionPick p = r.pick();
        String q = "[Thử nghiệm " + n + "] Câu hỏi " + p.angle() + " về " + r.topicName() + " cấp " + p.level() + "?";
        TutorReference ref = new TutorReference(List.of("Ý bắt buộc A", "Ý bắt buộc B", "Ý bắt buộc C"),
            List.of("Ý cộng điểm"), List.of("Hiểu lầm hay gặp"), "Đáp án mẫu thử nghiệm cho câu " + n + ".");
        return new AiResult<>(new GeneratedQuestion(q, ref, List.of("Gợi ý 1: nghĩ về ý A.", "Gợi ý 2: còn thiếu ý B và C.")),
            new AiCall("stub", "stub", false, 0, 0));
    }

    @Override
    public AiResult<GradeResult> grade(GradeRequest r) {
        String a = r.answer().toLowerCase();
        GradeResult g;
        if (a.contains("một phần")) {
            g = new GradeResult(GradeResult.PARTIAL, 50, List.of("Ý bắt buộc A"), List.of("Ý bắt buộc B", "Ý bắt buộc C"), List.of(), "Đúng một phần, còn thiếu B và C.");
        } else if (a.contains("đúng")) {
            g = new GradeResult(GradeResult.CORRECT, 90, List.of("Ý bắt buộc A", "Ý bắt buộc B", "Ý bắt buộc C"), List.of(), List.of(), "Tốt, đủ các ý chính.");
        } else {
            g = new GradeResult(GradeResult.INCORRECT, 10, List.of(), List.of("Ý bắt buộc A", "Ý bắt buộc B", "Ý bắt buộc C"), List.of(), "Chưa đúng trọng tâm.");
        }
        return new AiResult<>(g, new AiCall("stub", "stub", false, 0, 0));
    }

    @Override
    public boolean isConfigured() {
        return true;
    }
}
