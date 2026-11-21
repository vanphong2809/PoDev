package com.interviewvault.srs;

public enum Mastery {
    NEW, LEARNING, MASTERED;

    /** Khoảng cách ôn ≥ 21 ngày coi là đã thành thạo. */
    public static final int MASTERED_INTERVAL_DAYS = 21;

    /** @param intervalDays null nếu người dùng chưa từng ôn câu này */
    public static Mastery of(Integer intervalDays) {
        if (intervalDays == null) {
            return NEW;
        }
        return intervalDays >= MASTERED_INTERVAL_DAYS ? MASTERED : LEARNING;
    }
}
