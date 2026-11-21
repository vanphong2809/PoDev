package com.interviewvault.srs;

/** Trạng thái lặp lại ngắt quãng của một câu hỏi với một người dùng. */
public record SrsState(double ease, int intervalDays, int repetitions, int lapses, int reviewCount) {

    public static final double INITIAL_EASE = 2.5;

    public static SrsState initial() {
        return new SrsState(INITIAL_EASE, 0, 0, 0, 0);
    }
}
