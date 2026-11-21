package com.interviewvault.tutor;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class TextSimilarityTest {

    @Test
    void detectsRephrasedRecentQuestion() {
        String recent = "Vì sao Kafka consumer có thể xử lý trùng message khi rebalance xảy ra?";
        String cand = "Vì sao consumer Kafka có thể xử lý trùng message khi xảy ra rebalance?";
        assertThat(TextSimilarity.isDuplicate(cand, List.of(), List.of(recent))).isTrue();
    }

    @Test
    void detectsQuestionThatContainsBankTitle() {
        String title = "Redis Cluster chia khoá theo hash slot như thế nào?";
        String cand = "Hãy giải thích Redis Cluster chia khoá theo hash slot như thế nào và vì sao cần hash tag.";
        assertThat(TextSimilarity.isDuplicate(cand, List.of(title), List.of())).isTrue();
    }

    @Test
    void differentQuestionOnSameTopicIsNotDuplicate() {
        String title = "Redis Cluster chia khoá theo hash slot như thế nào?";
        String recent = "Cache stampede là gì và cách phòng tránh trong Redis?";
        String cand = "Khi Redis dùng làm hàng đợi, Streams khác List ở điểm nào về xác nhận đã xử lý?";
        assertThat(TextSimilarity.isDuplicate(cand, List.of(title), List.of(recent))).isFalse();
    }
}
