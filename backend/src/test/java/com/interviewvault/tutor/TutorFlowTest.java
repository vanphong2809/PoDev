package com.interviewvault.tutor;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class TutorFlowTest {

    private static GradeResult g(String verdict, int score, List<String> misconceptions) {
        return new GradeResult(verdict, score, List.of(), List.of(), misconceptions, "");
    }

    @Test
    void correctOnFirstTryPassesImmediately() {
        var d = TutorFlow.decide(0, g(GradeResult.CORRECT, 90, List.of()), 70);
        assertThat(d.passed()).isTrue();
        assertThat(d.step()).isEqualTo(TutorFlow.Step.NEXT_QUESTION);
        assertThat(d.outcome()).isEqualTo(TutorQuestion.PASSED);
    }

    @Test
    void passAfterHintIsRecordedAsPassedWithHint() {
        var d = TutorFlow.decide(1, g(GradeResult.CORRECT, 85, List.of()), 70);
        assertThat(d.outcome()).isEqualTo(TutorQuestion.PASSED_WITH_HINT);
    }

    @Test
    void wrongGivesHint1ThenHint2ThenReveal() {
        var wrong = g(GradeResult.INCORRECT, 10, List.of());
        assertThat(TutorFlow.decide(0, wrong, 70).step()).isEqualTo(TutorFlow.Step.HINT);
        assertThat(TutorFlow.decide(1, wrong, 70).step()).isEqualTo(TutorFlow.Step.HINT);
        var last = TutorFlow.decide(2, wrong, 70);
        assertThat(last.step()).isEqualTo(TutorFlow.Step.REVEAL);
        assertThat(last.outcome()).isEqualTo(TutorQuestion.REVEALED);
        assertThat(last.passed()).isFalse();
    }

    @Test
    void partialAboveThresholdWithoutMisconceptionPasses() {
        assertThat(TutorFlow.isPass(g(GradeResult.PARTIAL, 75, List.of()), 70)).isTrue();
        assertThat(TutorFlow.isPass(g(GradeResult.PARTIAL, 75, List.of("nhầm A với B")), 70)).isFalse();
        assertThat(TutorFlow.isPass(g(GradeResult.PARTIAL, 60, List.of()), 70)).isFalse();
    }

    @Test
    void dontKnowNeverPasses() {
        assertThat(TutorFlow.isPass(GradeResult.dontKnow(), 0)).isFalse();
        assertThat(TutorFlow.decide(0, GradeResult.dontKnow(), 70).step()).isEqualTo(TutorFlow.Step.HINT);
        assertThat(TutorFlow.decide(2, GradeResult.dontKnow(), 70).step()).isEqualTo(TutorFlow.Step.REVEAL);
    }
}
