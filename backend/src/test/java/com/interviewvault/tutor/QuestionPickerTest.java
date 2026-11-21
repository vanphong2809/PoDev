package com.interviewvault.tutor;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class QuestionPickerTest {

    @Test
    void coversAllTopicsAndNeverRepeatsLastTopic() {
        SplittableRandom rnd = new SplittableRandom(42);
        Map<String, Integer> topics = new HashMap<>();
        Map<String, Integer> levels = new HashMap<>();
        String last = null;
        int n = 20_000;
        for (int i = 0; i < n; i++) {
            QuestionPick p = QuestionPicker.pick(last, rnd);
            assertThat(p.topic()).isNotEqualTo(last);
            assertThat(QuestionPicker.ANGLES).contains(p.angle());
            topics.merge(p.topic(), 1, Integer::sum);
            levels.merge(p.level(), 1, Integer::sum);
            last = p.topic();
        }
        assertThat(topics).hasSize(QuestionPicker.TOPICS.size());
        double even = (double) n / QuestionPicker.TOPICS.size();
        topics.values().forEach(c -> assertThat(c).isBetween((int) (even * 0.85), (int) (even * 1.15)));
        // Tỉ lệ cấp độ 30/40/25/5 (sai số ±2 điểm phần trăm)
        assertThat(levels.get("basic") * 100.0 / n).isBetween(28.0, 32.0);
        assertThat(levels.get("intermediate") * 100.0 / n).isBetween(38.0, 42.0);
        assertThat(levels.get("advanced") * 100.0 / n).isBetween(23.0, 27.0);
        assertThat(levels.get("expert") * 100.0 / n).isBetween(3.5, 6.5);
    }
}
