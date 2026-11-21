package com.interviewvault.service;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Luật chấm bài thi (lớp thuần, dễ kiểm thử):
 * - Một câu đúng khi tập phương án chọn trùng khít tập đáp án (chọn thiếu hoặc thừa đều sai, bỏ trống là sai).
 * - Có 5 câu "kiến thức nền tảng" (must_know): sai bất kỳ câu nào là TRƯỢT, bất kể tổng điểm.
 * - Đạt khi đúng TRÊN 45/50 câu (tức ≥ {@value #PASS_MIN_CORRECT}) và không sai câu nền tảng nào.
 */
public final class ExamGrader {

    /** "Trên 45/50" hiểu là ít nhất 46 câu đúng. */
    public static final int PASS_MIN_CORRECT = 46;

    public record Item(String id, List<Integer> answers, boolean mustKnow) {}

    public record Result(int correct, int total, int mustKnowTotal, int mustKnowWrong, boolean passed) {
        public boolean failedMustKnow() { return mustKnowWrong > 0; }
    }

    private ExamGrader() {}

    public static boolean isCorrect(List<Integer> correct, List<Integer> selected) {
        if (selected == null || selected.isEmpty()) {
            return false;
        }
        Set<Integer> want = new HashSet<>(correct);
        Set<Integer> got = new HashSet<>(selected);
        return want.equals(got);
    }

    public static Result grade(List<Item> items, Map<String, List<Integer>> answers) {
        int correct = 0;
        int mustTotal = 0;
        int mustWrong = 0;
        for (Item it : items) {
            boolean ok = isCorrect(it.answers(), answers.get(it.id()));
            if (ok) {
                correct++;
            }
            if (it.mustKnow()) {
                mustTotal++;
                if (!ok) {
                    mustWrong++;
                }
            }
        }
        boolean passed = correct >= PASS_MIN_CORRECT && mustWrong == 0;
        return new Result(correct, items.size(), mustTotal, mustWrong, passed);
    }
}
