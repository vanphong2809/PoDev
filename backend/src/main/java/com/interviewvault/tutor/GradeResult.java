package com.interviewvault.tutor;

import java.util.List;

/**
 * Kết quả AI chấm một câu trả lời. {@code verdict}: CORRECT | PARTIAL | INCORRECT | NO_ANSWER; {@code score}: 0–100.
 * AI chỉ chấm; việc đạt hay chưa và bước tiếp theo do {@link TutorFlow} quyết định.
 */
public record GradeResult(String verdict, int score, List<String> covered, List<String> missing,
                          List<String> misconceptions, String feedback) {

    public static final String CORRECT = "CORRECT";
    public static final String PARTIAL = "PARTIAL";
    public static final String INCORRECT = "INCORRECT";
    public static final String NO_ANSWER = "NO_ANSWER";

    public GradeResult {
        covered = covered == null ? List.of() : List.copyOf(covered);
        missing = missing == null ? List.of() : List.copyOf(missing);
        misconceptions = misconceptions == null ? List.of() : List.copyOf(misconceptions);
        feedback = feedback == null ? "" : feedback;
        score = Math.max(0, Math.min(100, score));
    }

    /** Kết quả dùng khi người dùng bấm "Tôi không biết": không gọi AI. */
    public static GradeResult dontKnow() {
        return new GradeResult(NO_ANSWER, 0, List.of(), List.of(), List.of(), "");
    }
}
