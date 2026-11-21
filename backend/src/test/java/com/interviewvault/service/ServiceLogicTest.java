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
    void likePatternEscapesWildcards() {
        assertThat(ContentQueryService.likePattern("  100%_Java\\ ")).isEqualTo("%100\\%\\_java\\\\%");
    }
}
