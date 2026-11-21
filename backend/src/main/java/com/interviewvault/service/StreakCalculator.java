package com.interviewvault.service;

import java.time.LocalDate;
import java.util.Set;

/** Tính chuỗi ngày học liên tiếp. Lớp thuần để kiểm thử. */
public final class StreakCalculator {

    private StreakCalculator() {}

    /**
     * Chuỗi hiện tại: đếm lùi từ hôm nay; nếu hôm nay chưa học thì vẫn giữ chuỗi tới hôm qua
     * (người dùng còn cả ngày để học).
     */
    public static int currentStreak(Set<LocalDate> activeDays, LocalDate today) {
        LocalDate cursor = activeDays.contains(today) ? today : today.minusDays(1);
        int n = 0;
        while (activeDays.contains(cursor)) {
            n++;
            cursor = cursor.minusDays(1);
        }
        return n;
    }

    public static int longestStreak(Set<LocalDate> activeDays) {
        int best = 0;
        for (LocalDate d : activeDays) {
            if (activeDays.contains(d.minusDays(1))) {
                continue; // không phải đầu chuỗi
            }
            int len = 0;
            LocalDate c = d;
            while (activeDays.contains(c)) {
                len++;
                c = c.plusDays(1);
            }
            best = Math.max(best, len);
        }
        return best;
    }
}
