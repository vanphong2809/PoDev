package com.interviewvault.srs;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class SrsSchedulerTest {

    private final SrsScheduler scheduler = new SrsScheduler();
    private final Instant now = Instant.parse("2026-11-12T00:00:00Z");

    private SrsState run(Grade... grades) {
        SrsState s = SrsState.initial();
        for (Grade g : grades) {
            s = scheduler.next(s, g, now).state();
        }
        return s;
    }

    @Test
    void goodProgressionIs1Then3ThenGrowsByEase() {
        assertThat(run(Grade.GOOD).intervalDays()).isEqualTo(1);
        assertThat(run(Grade.GOOD, Grade.GOOD).intervalDays()).isEqualTo(3);
        assertThat(run(Grade.GOOD, Grade.GOOD, Grade.GOOD).intervalDays()).isEqualTo(8);   // round(3 * 2.5)
        assertThat(run(Grade.GOOD, Grade.GOOD, Grade.GOOD, Grade.GOOD).intervalDays()).isEqualTo(20);
    }

    @Test
    void forgotResetsAndSchedulesRelearnInTenMinutes() {
        SrsState learned = run(Grade.GOOD, Grade.GOOD, Grade.GOOD);
        SrsScheduler.Schedule s = scheduler.next(learned, Grade.FORGOT, now);

        assertThat(s.state().repetitions()).isZero();
        assertThat(s.state().intervalDays()).isZero();
        assertThat(s.state().lapses()).isEqualTo(1);
        assertThat(s.state().ease()).isEqualTo(2.3, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(s.dueAt()).isEqualTo(now.plus(Duration.ofMinutes(10)));
    }

    @Test
    void easeNeverDropsBelowMinimumNorExceedsMaximum() {
        Grade[] forgot = new Grade[30];
        java.util.Arrays.fill(forgot, Grade.FORGOT);
        assertThat(run(forgot).ease()).isEqualTo(SrsScheduler.MIN_EASE);

        Grade[] easy = new Grade[30];
        java.util.Arrays.fill(easy, Grade.EASY);
        assertThat(run(easy).ease()).isLessThanOrEqualTo(SrsScheduler.MAX_EASE);
    }

    @Test
    void intervalIsCappedAtOneYear() {
        Grade[] easy = new Grade[40];
        java.util.Arrays.fill(easy, Grade.EASY);
        assertThat(run(easy).intervalDays()).isEqualTo(SrsScheduler.MAX_INTERVAL_DAYS);
    }

    @Test
    void intervalAlwaysGrowsOnPassingGradesAfterSecondReview() {
        SrsState s = run(Grade.GOOD, Grade.GOOD);
        for (Grade g : new Grade[] {Grade.HARD, Grade.GOOD, Grade.EASY, Grade.HARD}) {
            SrsState next = scheduler.next(s, g, now).state();
            assertThat(next.intervalDays()).isGreaterThan(s.intervalDays());
            s = next;
        }
    }

    @Test
    void reviewCountIncrementsAndDueDateMatchesInterval() {
        SrsScheduler.Schedule s = scheduler.next(SrsState.initial(), Grade.EASY, now);
        assertThat(s.state().reviewCount()).isEqualTo(1);
        assertThat(s.state().intervalDays()).isEqualTo(3);
        assertThat(s.dueAt()).isEqualTo(now.plus(Duration.ofDays(3)));
    }

    @Test
    void masteryThresholds() {
        assertThat(Mastery.of(null)).isEqualTo(Mastery.NEW);
        assertThat(Mastery.of(0)).isEqualTo(Mastery.LEARNING);
        assertThat(Mastery.of(20)).isEqualTo(Mastery.LEARNING);
        assertThat(Mastery.of(21)).isEqualTo(Mastery.MASTERED);
    }

    @Test
    void gradeValuesMapToOrdinals() {
        assertThat(Grade.fromValue(0)).isEqualTo(Grade.FORGOT);
        assertThat(Grade.fromValue(3)).isEqualTo(Grade.EASY);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> Grade.fromValue(4))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
