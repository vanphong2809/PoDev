package com.interviewvault.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ServiceLogicTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 12);

    @Test
    void streakCountsBackFromToday() {
        Set<LocalDate> days = Set.of(TODAY, TODAY.minusDays(1), TODAY.minusDays(2), TODAY.minusDays(4));
        assertThat(StreakCalculator.currentStreak(days, TODAY)).isEqualTo(3);
    }

    @Test
    void streakSurvivesIfTodayNotYetStudied() {
        Set<LocalDate> days = Set.of(TODAY.minusDays(1), TODAY.minusDays(2));
        assertThat(StreakCalculator.currentStreak(days, TODAY)).isEqualTo(2);
    }

    @Test
    void streakBreaksAfterMissingYesterday() {
        Set<LocalDate> days = Set.of(TODAY.minusDays(2), TODAY.minusDays(3));
        assertThat(StreakCalculator.currentStreak(days, TODAY)).isZero();
        assertThat(StreakCalculator.currentStreak(Set.of(), TODAY)).isZero();
    }

    @Test
    void longestStreakFindsBestRun() {
        Set<LocalDate> days = Set.of(
            TODAY, TODAY.minusDays(1),
            TODAY.minusDays(10), TODAY.minusDays(11), TODAY.minusDays(12), TODAY.minusDays(13));
        assertThat(StreakCalculator.longestStreak(days)).isEqualTo(4);
        assertThat(StreakCalculator.longestStreak(Set.of())).isZero();
    }

    @Test
    void mockScoreTreatsUnansweredAsZero() {
        assertThat(MockScoring.scorePercent(List.of())).isZero();
        assertThat(MockScoring.scorePercent(Arrays.asList(3, 3, 3, 3))).isEqualTo(100);
        assertThat(MockScoring.scorePercent(Arrays.asList(0, 0))).isZero();
        assertThat(MockScoring.scorePercent(Arrays.asList(3, null))).isEqualTo(50);
        assertThat(MockScoring.scorePercent(Arrays.asList(2, 1, null, 3))).isEqualTo(50); // 6/12
    }

    @Test
    void reviewDaysUseLegacyZoneNamesWithoutTheDatabase() {
        // macOS gửi "Asia/Saigon"; Postgres bản Debian không còn tên này nên phải gom ngày ở Java.
        java.time.ZoneId saigon = ProgressService.parseZone("Asia/Saigon");
        List<java.time.Instant> times = List.of(
            java.time.Instant.parse("2026-11-22T16:59:00Z"),  // 23:59 ngày 22/11 giờ Việt Nam
            java.time.Instant.parse("2026-11-22T17:01:00Z"),  // 00:01 ngày 23/11
            java.time.Instant.parse("2026-11-23T03:00:00Z"));
        assertThat(ProgressService.countPerDay(times, saigon)).containsExactlyInAnyOrderEntriesOf(java.util.Map.of(
            LocalDate.of(2026, 11, 22), 1L,
            LocalDate.of(2026, 11, 23), 2L));
        assertThat(ProgressService.countPerDay(times, saigon))
            .isEqualTo(ProgressService.countPerDay(times, ProgressService.parseZone("Asia/Ho_Chi_Minh")));
    }

    @Test
    void activeDaysCombineReviewsStudyTimeAndOtherLearningActivities() {
        java.time.ZoneId vn = ProgressService.parseZone("Asia/Ho_Chi_Minh");
        LocalDate day1 = LocalDate.of(2026, 11, 21);
        LocalDate day2 = LocalDate.of(2026, 11, 22);
        LocalDate day3 = LocalDate.of(2026, 11, 23);

        // Không có lượt review_log nào nhưng vẫn học qua đọc bài / study_time / trắc nghiệm
        Set<LocalDate> active = ProgressService.collectActiveDays(
            Set.of(),
            List.of(day1),
            List.of(
                java.time.Instant.parse("2026-11-22T15:00:00Z"), // 22:00 ngày 22/11 giờ VN
                java.time.Instant.parse("2026-11-22T17:30:00Z")  // 00:30 ngày 23/11 giờ VN
            ),
            vn);

        assertThat(active).containsExactlyInAnyOrder(day1, day2, day3);
        assertThat(StreakCalculator.currentStreak(active, day3)).isEqualTo(3);
        assertThat(StreakCalculator.longestStreak(active)).isEqualTo(3);
    }

    @Test
    void likePatternEscapesWildcards() {
        assertThat(ContentQueryService.likePattern("  100%_Java\\ ")).isEqualTo("%100\\%\\_java\\\\%");
    }
}
