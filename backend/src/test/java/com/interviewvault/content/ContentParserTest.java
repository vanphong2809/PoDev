package com.interviewvault.content;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class ContentParserTest {

    private static final String ARTICLE = """
        ---
        id: art-sample
        slug: sample
        title: "Bài mẫu"
        summary: "Tóm tắt ngắn."
        topic: java
        subtopic: "JVM & GC"
        level: advanced
        readTimeMin: 7
        tags: [gc, jvm]
        updatedAt: 2026-11-10
        relatedQuestions: [q-java-01]
        relatedArticles: []
        ---

        Đoạn mở đầu.

        ## 1. Mục một

        ```text
        ## Key takeaways
        dòng này nằm trong code fence, không được tách
        ```

        ## Key takeaways

        - Ý một
        - Ý hai
        - Ý ba
        """;

    @Test
    void parsesArticleAndSplitsKeyTakeaways() {
        ParsedArticle a = ContentParser.parseArticle("sample.md", ARTICLE.stripIndent());

        assertThat(a.id()).isEqualTo("art-sample");
        assertThat(a.level()).isEqualTo("advanced");
        assertThat(a.levelRank()).isEqualTo(3);
        assertThat(a.updatedOn()).isEqualTo(LocalDate.of(2026, 11, 10));
        assertThat(a.tags()).containsExactly("gc", "jvm");
        assertThat(a.relatedQuestions()).containsExactly("q-java-01");
        assertThat(a.keyTakeaways()).containsExactly("Ý một", "Ý hai", "Ý ba");
        assertThat(a.bodyMd()).contains("Đoạn mở đầu.").contains("dòng này nằm trong code fence");
        assertThat(a.bodyMd()).doesNotContain("Ý một");
        assertThat(a.contentHash()).hasSize(64);
    }

    @Test
    void rejectsArticleWithoutKeyTakeaways() {
        String bad = ARTICLE.stripIndent().replace("## Key takeaways\n\n- Ý một\n- Ý hai\n- Ý ba\n", "");
        assertThatThrownBy(() -> ContentParser.parseArticle("bad.md", bad))
            .isInstanceOf(ContentException.class).hasMessageContaining("Key takeaways");
    }

    @Test
    void rejectsIdThatDoesNotMatchSlug() {
        String bad = ARTICLE.stripIndent().replace("id: art-sample", "id: art-other");
        assertThatThrownBy(() -> ContentParser.parseArticle("bad.md", bad))
            .isInstanceOf(ContentException.class).hasMessageContaining("id phải là");
    }

    @Test
    void rejectsUnknownTopic() {
        String bad = ARTICLE.stripIndent().replace("topic: java", "topic: cobol");
        assertThatThrownBy(() -> ContentParser.parseArticle("bad.md", bad))
            .isInstanceOf(ContentException.class).hasMessageContaining("topic không hợp lệ");
    }

    private static final String QUESTIONS = """
        topic: java
        questions:
          - id: q-java-01
            title: "Câu hỏi?"
            subtopic: "Core"
            level: basic
            frequent: true
            tags: [a]
            estimatedSeconds: 120
            article: art-sample
            short: |
              Trả lời ngắn.
            detail: |
              Chi tiết.
            code:
              language: java
              text: |
                int x = 1;
            followups:
              - "Một"
              - "Hai"
            pitfalls:
              - "Bẫy"
          - id: q-java-02
            title: "Không code"
            subtopic: "Core"
            level: intermediate
            frequent: false
            tags: [b]
            estimatedSeconds: 60
            article: null
            short: "s"
            detail: "d"
            code: null
            followups: ["a", "b"]
            pitfalls: ["p"]
        """;

    @Test
    void parsesQuestions() {
        List<ParsedQuestion> qs = ContentParser.parseQuestions("java.yml", QUESTIONS.stripIndent());

        assertThat(qs).hasSize(2);
        ParsedQuestion q1 = qs.get(0);
        assertThat(q1.frequent()).isTrue();
        assertThat(q1.articleId()).isEqualTo("art-sample");
        assertThat(q1.codeLanguage()).isEqualTo("java");
        assertThat(q1.codeText()).isEqualTo("int x = 1;");
        assertThat(q1.shortAnswer()).isEqualTo("Trả lời ngắn.");
        assertThat(q1.levelRank()).isEqualTo(1);

        ParsedQuestion q2 = qs.get(1);
        assertThat(q2.articleId()).isNull();
        assertThat(q2.codeText()).isNull();
    }

    @Test
    void rejectsQuestionWithSingleFollowup() {
        String bad = QUESTIONS.stripIndent().replace("followups: [\"a\", \"b\"]", "followups: [\"a\"]");
        assertThatThrownBy(() -> ContentParser.parseQuestions("java.yml", bad))
            .isInstanceOf(ContentException.class).hasMessageContaining("followups");
    }

    @Test
    void rejectsIdWithWrongTopicPrefix() {
        String bad = QUESTIONS.stripIndent().replace("id: q-java-02", "id: q-kafka-02");
        assertThatThrownBy(() -> ContentParser.parseQuestions("java.yml", bad))
            .isInstanceOf(ContentException.class).hasMessageContaining("id phải có dạng");
    }

    /** Kiểm tra thật trên thư mục content/ của repo (bỏ qua nếu chạy ngoài repo). */
    @Test
    void realContentParsesAndCrossLinksAreConsistent() throws IOException {
        Path root = Path.of("..", "content");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isDirectory(root.resolve("articles")));

        List<ParsedArticle> articles = new ArrayList<>();
        try (Stream<Path> s = Files.list(root.resolve("articles"))) {
            for (Path p : s.filter(f -> f.toString().endsWith(".md")).sorted().toList()) {
                articles.add(ContentParser.parseArticle(p.getFileName().toString(), Files.readString(p)));
            }
        }
        List<ParsedQuestion> questions = new ArrayList<>();
        try (Stream<Path> s = Files.list(root.resolve("questions"))) {
            for (Path p : s.filter(f -> f.toString().endsWith(".yml")).sorted().toList()) {
                questions.addAll(ContentParser.parseQuestions(p.getFileName().toString(), Files.readString(p)));
            }
        }
        assertThat(articles).isNotEmpty();
        assertThat(questions).isNotEmpty();
        ContentImporter.validateCrossLinks(articles, questions); // ném ContentException nếu lệch

        List<ParsedQuiz> quizzes = new ArrayList<>();
        if (Files.isDirectory(root.resolve("quizzes"))) {
            try (Stream<Path> s = Files.list(root.resolve("quizzes"))) {
                for (Path p : s.filter(f -> f.toString().endsWith(".yml")).sorted().toList()) {
                    quizzes.addAll(ContentParser.parseQuizzes(p.getFileName().toString(), Files.readString(p)));
                }
            }
        }
        ContentImporter.validateQuizzes(articles, quizzes);
    }

    // ------------------------------------------------------------- quizzes

    private static String quiz(String type, String answer, String options) {
        return """
            topic: java
            quizzes:
              - id: qz-java-01
                type: %s
                subtopic: "Core"
                level: basic
                tags: [string, equals]
                question: |
                  `==` so sánh gì?
                options:
            %s
                answer: %s
                explanation: |
                  Giải thích.
                article: null
            """.formatted(type, options, answer);
    }

    private static final String FOUR_OPTIONS = """
                  - "Tham chiếu"
                  - "Nội dung"
                  - "Hash"
                  - "Độ dài"
        """;

    @Test
    void parsesSingleChoiceQuiz() {
        List<ParsedQuiz> out = ContentParser.parseQuizzes("java.yml", quiz("single", "[B]", FOUR_OPTIONS));
        assertThat(out).hasSize(1);
        ParsedQuiz z = out.get(0);
        assertThat(z.kind()).isEqualTo("single");
        assertThat(z.answers()).containsExactly(1);
        assertThat(z.options()).hasSize(4);
        assertThat(z.levelRank()).isEqualTo(1);
        assertThat(z.articleId()).isNull();
        assertThat(z.codeText()).isNull();
    }

    @Test
    void parsesMultipleChoiceQuizAndSortsAnswers() {
        ParsedQuiz z = ContentParser.parseQuizzes("java.yml", quiz("multiple", "[C, A]", FOUR_OPTIONS)).get(0);
        assertThat(z.kind()).isEqualTo("multiple");
        assertThat(z.answers()).containsExactly(0, 2);
    }

    @Test
    void rejectsQuizWithWrongAnswerCountOrOptions() {
        assertThatThrownBy(() -> ContentParser.parseQuizzes("java.yml", quiz("single", "[A, B]", FOUR_OPTIONS)))
            .isInstanceOf(ContentException.class).hasMessageContaining("đúng 1 đáp án");
        assertThatThrownBy(() -> ContentParser.parseQuizzes("java.yml", quiz("multiple", "[A]", FOUR_OPTIONS)))
            .isInstanceOf(ContentException.class).hasMessageContaining("2–3 đáp án");
        assertThatThrownBy(() -> ContentParser.parseQuizzes("java.yml", quiz("single", "[E]", FOUR_OPTIONS)))
            .isInstanceOf(ContentException.class).hasMessageContaining("A, B, C, D");
        String three = """
                  - "a"
                  - "b"
                  - "c"
            """;
        assertThatThrownBy(() -> ContentParser.parseQuizzes("java.yml", quiz("single", "[A]", three)))
            .isInstanceOf(ContentException.class).hasMessageContaining("4 phương án");
        String dup = """
                  - "a"
                  - "a"
                  - "c"
                  - "d"
            """;
        assertThatThrownBy(() -> ContentParser.parseQuizzes("java.yml", quiz("single", "[A]", dup)))
            .isInstanceOf(ContentException.class).hasMessageContaining("trùng");
    }

    @Test
    void rejectsUnquotedNumericOption() {
        String numeric = """
                  - 1
                  - "b"
                  - "c"
                  - "d"
            """;
        assertThatThrownBy(() -> ContentParser.parseQuizzes("java.yml", quiz("single", "[A]", numeric)))
            .isInstanceOf(ContentException.class);
    }
}
