package com.interviewvault.exam;

import static org.assertj.core.api.Assertions.assertThat;

import com.interviewvault.content.ExamParser;
import com.interviewvault.content.ParsedExam;
import com.interviewvault.service.ExamGrader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ExamRulesTest {

    private static List<ExamGrader.Item> fifty(int mustAt) {
        List<ExamGrader.Item> items = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            items.add(new ExamGrader.Item("q" + i, List.of(0), i < mustAt));
        }
        return items;
    }

    private static Map<String, List<Integer>> allCorrectExcept(int... wrong) {
        Map<String, List<Integer>> a = new HashMap<>();
        for (int i = 0; i < 50; i++) {
            a.put("q" + i, List.of(0));
        }
        for (int w : wrong) {
            a.put("q" + w, List.of(1));
        }
        return a;
    }

    @Test
    void passesWithMoreThan45CorrectAndAllMustKnowRight() {
        // 4 câu sai (ngoài nhóm nền tảng) → 46 đúng → đạt
        var r = ExamGrader.grade(fifty(5), allCorrectExcept(10, 11, 12, 13));
        assertThat(r.correct()).isEqualTo(46);
        assertThat(r.passed()).isTrue();
    }

    @Test
    void exactly45CorrectIsNotEnough() {
        var r = ExamGrader.grade(fifty(5), allCorrectExcept(10, 11, 12, 13, 14));
        assertThat(r.correct()).isEqualTo(45);
        assertThat(r.passed()).isFalse();
        assertThat(r.failedMustKnow()).isFalse();
    }

    @Test
    void anyWrongMustKnowFailsEvenWithHighScore() {
        var r = ExamGrader.grade(fifty(5), allCorrectExcept(2)); // 49/50 nhưng sai 1 câu nền tảng
        assertThat(r.correct()).isEqualTo(49);
        assertThat(r.failedMustKnow()).isTrue();
        assertThat(r.mustKnowWrong()).isEqualTo(1);
        assertThat(r.passed()).isFalse();
    }

    @Test
    void multipleChoiceNeedsExactSet() {
        assertThat(ExamGrader.isCorrect(List.of(0, 2), List.of(2, 0))).isTrue();
        assertThat(ExamGrader.isCorrect(List.of(0, 2), List.of(0))).isFalse();
        assertThat(ExamGrader.isCorrect(List.of(0, 2), List.of(0, 1, 2))).isFalse();
        assertThat(ExamGrader.isCorrect(List.of(0), null)).isFalse();
        assertThat(ExamGrader.isCorrect(List.of(0), List.of())).isFalse();
    }

    @Test
    void realExamContentMatchesTheRules() throws IOException {
        Path dir = Path.of("../content/exams");
        List<ParsedExam> exams = new ArrayList<>();
        try (var files = Files.list(dir)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".yml")).sorted().toList()) {
                exams.add(ExamParser.parse(p.getFileName().toString(), Files.readString(p, StandardCharsets.UTF_8)));
            }
        }
        assertThat(exams).hasSize(60);
        Set<String> ids = new HashSet<>();
        for (ParsedExam e : exams) {
            assertThat(e.questions()).as(e.id()).hasSize(50);
            long reusedInExam = e.questions().stream().filter(q -> q.sourceQuiz() != null).count();
            assertThat(reusedInExam).as(e.id() + " câu dùng lại (≤ 10%)").isLessThanOrEqualTo(5);
            assertThat(e.questions().stream().filter(q -> q.kind().equals("multiple")).count()).as(e.id() + " chọn nhiều").isEqualTo(5);
            assertThat(e.questions().stream().filter(ParsedExam.Q::mustKnow).count()).as(e.id() + " nền tảng").isEqualTo(5);
            assertThat(e.questions().stream().map(ParsedExam.Q::topic).distinct().count()).as(e.id() + " số chủ đề").isGreaterThanOrEqualTo(10);
            e.questions().forEach(q -> assertThat(ids.add(q.id())).as(q.id()).isTrue());
        }
        long reused = exams.stream().flatMap(e -> e.questions().stream()).filter(q -> q.sourceQuiz() != null).count();
        assertThat(reused).as("câu dùng lại từ menu Trắc nghiệm (≤ 10% tổng số câu)").isLessThanOrEqualTo(exams.size() * 5L);
    }
}
