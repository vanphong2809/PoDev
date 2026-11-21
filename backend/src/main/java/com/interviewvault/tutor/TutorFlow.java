package com.interviewvault.tutor;

/**
 * Luồng xử lý một câu hỏi (thuần, không gọi AI hay DB): sau mỗi lần chấm quyết định đạt/gợi ý/hiện đáp án.
 * Tối đa 2 gợi ý; chưa đạt sau gợi ý 2 thì hiện đáp án.
 */
public final class TutorFlow {

    public static final int MAX_HINTS = 2;

    private TutorFlow() {}

    public enum Step { NEXT_QUESTION, HINT, REVEAL }

    /** {@code outcome} chỉ có khi câu kết thúc (NEXT_QUESTION hoặc REVEAL). */
    public record Decision(boolean passed, Step step, String outcome) {}

    /** Đạt khi AI kết luận CORRECT, hoặc điểm ≥ ngưỡng mà không có ý hiểu sai và không phải bỏ trống. */
    public static boolean isPass(GradeResult g, int passScore) {
        if (GradeResult.CORRECT.equals(g.verdict())) return true;
        if (GradeResult.NO_ANSWER.equals(g.verdict())) return false;
        return g.score() >= passScore && g.misconceptions().isEmpty();
    }

    public static Decision decide(int hintsUsed, GradeResult g, int passScore) {
        if (isPass(g, passScore)) {
            return new Decision(true, Step.NEXT_QUESTION, hintsUsed == 0 ? TutorQuestion.PASSED : TutorQuestion.PASSED_WITH_HINT);
        }
        if (hintsUsed < MAX_HINTS) return new Decision(false, Step.HINT, null);
        return new Decision(false, Step.REVEAL, TutorQuestion.REVEALED);
    }
}
