package com.interviewvault.service;

import java.util.List;

/** Tính điểm mock interview. Lớp thuần. Điểm mỗi câu = grade (0..3); câu bỏ qua tính 0. */
public final class MockScoring {

    public static final int MAX_GRADE = 3;

    private MockScoring() {}

    /** @param grades mỗi phần tử là grade 0..3, hoặc null nếu chưa trả lời; tổng số câu = size(). */
    public static int scorePercent(List<Integer> grades) {
        if (grades.isEmpty()) {
            return 0;
        }
        int sum = 0;
        for (Integer g : grades) {
            sum += g == null ? 0 : g;
        }
        return (int) Math.round(sum * 100.0 / (MAX_GRADE * grades.size()));
    }
}
