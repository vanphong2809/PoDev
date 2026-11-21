package com.interviewvault.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.interviewvault.srs.Grade;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReviewSessionTest {

    private static final Instant T0 = Instant.parse("2026-11-20T08:00:00Z");

    @Test
    void recordsEachGradeAndFinishesWhenAllCardsAnswered() {
        ReviewSession s = new ReviewSession(UUID.randomUUID(), "kafka", 3, T0);
        s.record(Grade.FORGOT, T0.plusSeconds(10));
        s.record(Grade.GOOD, T0.plusSeconds(20));
        assertThat(s.getAnswered()).isEqualTo(2);
        assertThat(s.getForgot()).isEqualTo(1);
        assertThat(s.getGood()).isEqualTo(1);
        assertThat(s.getFinishedAt()).isNull();

        s.record(Grade.EASY, T0.plusSeconds(30));
        assertThat(s.getEasy()).isEqualTo(1);
        assertThat(s.getFinishedAt()).isEqualTo(T0.plusSeconds(30));
    }
}
