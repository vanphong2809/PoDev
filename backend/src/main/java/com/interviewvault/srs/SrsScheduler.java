package com.interviewvault.srs;

import java.time.Duration;
import java.time.Instant;

/**
 * Thuật toán lặp lại ngắt quãng (biến thể SM-2 với 4 mức tự chấm).
 *
 * <ul>
 *   <li>FORGOT: về đầu, ôn lại sau 10 phút, ease -0,20.</li>
 *   <li>HARD: tăng chậm (x1,2), ease -0,15.</li>
 *   <li>GOOD: 1 → 3 ngày → interval × ease.</li>
 *   <li>EASY: 3 → 7 ngày → interval × ease × 1,3, ease +0,15.</li>
 * </ul>
 * Lớp thuần, không trạng thái: dễ kiểm thử.
 */
public final class SrsScheduler {

    public static final double MIN_EASE = 1.3;
    public static final double MAX_EASE = 3.0;
    public static final int MAX_INTERVAL_DAYS = 365;
    public static final Duration RELEARN_DELAY = Duration.ofMinutes(10);

    public record Schedule(SrsState state, Instant dueAt) {}

    public Schedule next(SrsState prev, Grade grade, Instant now) {
        double ease = prev.ease();
        int reps = prev.repetitions();
        int interval = prev.intervalDays();
        int lapses = prev.lapses();

        switch (grade) {
            case FORGOT -> {
                reps = 0;
                lapses++;
                interval = 0;
                ease = Math.max(MIN_EASE, ease - 0.20);
            }
            case HARD -> {
                interval = reps == 0 ? 1 : Math.max(interval + 1, (int) Math.round(interval * 1.2));
                ease = Math.max(MIN_EASE, ease - 0.15);
                reps++;
            }
            case GOOD -> {
                interval = reps == 0 ? 1
                    : reps == 1 ? 3
                    : Math.max(interval + 1, (int) Math.round(interval * ease));
                reps++;
            }
            case EASY -> {
                interval = reps == 0 ? 3
                    : reps == 1 ? 7
                    : Math.max(interval + 1, (int) Math.round(interval * ease * 1.3));
                ease = Math.min(MAX_EASE, ease + 0.15);
                reps++;
            }
        }
        interval = Math.min(interval, MAX_INTERVAL_DAYS);

        Instant due = grade == Grade.FORGOT ? now.plus(RELEARN_DELAY) : now.plus(Duration.ofDays(interval));
        SrsState next = new SrsState(ease, interval, reps, lapses, prev.reviewCount() + 1);
        return new Schedule(next, due);
    }
}
