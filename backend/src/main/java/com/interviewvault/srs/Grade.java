package com.interviewvault.srs;

/** Tự chấm sau khi xem đáp án: Quên / Mơ hồ / Nhớ / Thành thạo. Giá trị DB = ordinal (0..3). */
public enum Grade {
    FORGOT, HARD, GOOD, EASY;

    public int value() {
        return ordinal();
    }

    public static Grade fromValue(int v) {
        Grade[] all = values();
        if (v < 0 || v >= all.length) {
            throw new IllegalArgumentException("grade không hợp lệ: " + v);
        }
        return all[v];
    }
}
