package com.interviewvault.content;

import com.interviewvault.domain.Level;
import com.interviewvault.domain.Topic;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * Phân tích file nội dung. Lớp thuần (không phụ thuộc Spring/DB) để kiểm thử dễ.
 * Định dạng: xem content/SPEC.md.
 */
public final class ContentParser {

    private static final Pattern FRONT_MATTER =
        Pattern.compile("\\A---\\n(.*?)\\n---\\n(.*)\\z", Pattern.DOTALL);
    private static final String KEY_TAKEAWAYS_HEADING = "## key takeaways";

    private ContentParser() {}

    // ------------------------------------------------------------ articles

    public static ParsedArticle parseArticle(String fileName, String raw) {
        String text = normalize(raw);
        Matcher m = FRONT_MATTER.matcher(text);
        if (!m.matches()) {
            throw new ContentException(fileName, "thiếu front matter (--- ... ---) ở đầu file");
        }
        Map<String, Object> fm = loadMap(fileName, m.group(1));

        String id = requiredString(fileName, fm, "id");
        String slug = requiredString(fileName, fm, "slug");
        String topic = requiredString(fileName, fm, "topic");
        String level = requiredString(fileName, fm, "level");
        Topic.fromSlug(topic).orElseThrow(() -> new ContentException(fileName, "topic không hợp lệ: " + topic));
        Level lv = Level.fromSlug(level)
            .orElseThrow(() -> new ContentException(fileName, "level không hợp lệ: " + level));
        if (!id.equals("art-" + slug)) {
            throw new ContentException(fileName, "id phải là 'art-" + slug + "', hiện là '" + id + "'");
        }

        String summary = requiredString(fileName, fm, "summary");
        if (summary.length() > 220) {
            throw new ContentException(fileName, "summary dài hơn 220 ký tự");
        }

        BodySplit split = splitKeyTakeaways(fileName, m.group(2));

        return new ParsedArticle(
            id, slug,
            requiredString(fileName, fm, "title"),
            summary, topic,
            requiredString(fileName, fm, "subtopic"),
            level, lv.rank(),
            requiredInt(fileName, fm, "readTimeMin"),
            stringList(fileName, fm, "tags", true),
            requiredDate(fileName, fm, "updatedAt"),
            stringList(fileName, fm, "relatedQuestions", false),
            stringList(fileName, fm, "relatedArticles", false),
            split.body(), split.takeaways(), sha256(text));
    }

    record BodySplit(String body, List<String> takeaways) {}

    /** Tách mục `## Key takeaways` (cuối bài) khỏi thân bài; bỏ qua dòng nằm trong code fence. */
    static BodySplit splitKeyTakeaways(String fileName, String body) {
        String[] lines = body.split("\n", -1);
        boolean inCode = false;
        int idx = -1;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.startsWith("```")) {
                inCode = !inCode;
            } else if (!inCode && line.strip().equalsIgnoreCase(KEY_TAKEAWAYS_HEADING)) {
                idx = i;
            }
        }
        if (idx < 0) {
            throw new ContentException(fileName, "thiếu mục cuối '## Key takeaways'");
        }
        List<String> bullets = new ArrayList<>();
        for (int i = idx + 1; i < lines.length; i++) {
            String s = lines[i].strip();
            if (s.startsWith("- ") || s.startsWith("* ")) {
                bullets.add(s.substring(2).strip());
            }
        }
        if (bullets.size() < 3 || bullets.size() > 6) {
            throw new ContentException(fileName, "Key takeaways cần 3–6 gạch đầu dòng, hiện có " + bullets.size());
        }
        String main = String.join("\n", List.of(lines).subList(0, idx)).strip();
        return new BodySplit(main, List.copyOf(bullets));
    }

    // ----------------------------------------------------------- questions

    public static List<ParsedQuestion> parseQuestions(String fileName, String raw) {
        Map<String, Object> root = loadMap(fileName, normalize(raw));
        String topic = requiredString(fileName, root, "topic");
        Topic.fromSlug(topic).orElseThrow(() -> new ContentException(fileName, "topic không hợp lệ: " + topic));

        Object qs = root.get("questions");
        if (!(qs instanceof List<?> list) || list.isEmpty()) {
            throw new ContentException(fileName, "thiếu danh sách 'questions'");
        }
        List<ParsedQuestion> out = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> rawMap)) {
                throw new ContentException(fileName, "mỗi câu hỏi phải là một map YAML");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> q = (Map<String, Object>) rawMap;
            out.add(parseQuestion(fileName, topic, q));
        }
        return out;
    }

    private static ParsedQuestion parseQuestion(String fileName, String topic, Map<String, Object> q) {
        String id = requiredString(fileName, q, "id");
        String where = fileName + "#" + id;
        if (!id.matches("^q-" + Pattern.quote(topic) + "-\\d{2}$")) {
            throw new ContentException(where, "id phải có dạng q-" + topic + "-NN");
        }
        String level = requiredString(where, q, "level");
        Level lv = Level.fromSlug(level)
            .orElseThrow(() -> new ContentException(where, "level không hợp lệ: " + level));

        Object freq = q.get("frequent");
        if (!(freq instanceof Boolean frequent)) {
            throw new ContentException(where, "frequent phải là true/false");
        }
        List<String> followups = stringList(where, q, "followups", true);
        if (followups.size() < 2) {
            throw new ContentException(where, "cần ít nhất 2 followups");
        }
        List<String> pitfalls = stringList(where, q, "pitfalls", true);

        String codeLang = null;
        String codeText = null;
        Object code = q.get("code");
        if (code != null) {
            if (!(code instanceof Map<?, ?> cm)) {
                throw new ContentException(where, "code phải là null hoặc {language, text}");
            }
            codeLang = asNonBlank(where, "code.language", cm.get("language"));
            codeText = asNonBlank(where, "code.text", cm.get("text")).stripTrailing();
        }

        Object art = q.get("article");
        String articleId = art == null ? null : asNonBlank(where, "article", art);

        return new ParsedQuestion(
            id, topic,
            requiredString(where, q, "subtopic"),
            requiredString(where, q, "title"),
            level, lv.rank(), frequent,
            stringList(where, q, "tags", true),
            requiredInt(where, q, "estimatedSeconds"),
            articleId,
            requiredString(where, q, "short"),
            requiredString(where, q, "detail"),
            codeLang, codeText, followups, pitfalls);
    }

    // ------------------------------------------------------------- quizzes

    private static final String LETTERS = "ABCD";

    /** Phân tích `content/quizzes/<topic>.yml`: câu trắc nghiệm 4 phương án, chọn 1 (single) hoặc nhiều (multiple). */
    public static List<ParsedQuiz> parseQuizzes(String fileName, String raw) {
        Map<String, Object> root = loadMap(fileName, normalize(raw));
        String topic = requiredString(fileName, root, "topic");
        Topic.fromSlug(topic).orElseThrow(() -> new ContentException(fileName, "topic không hợp lệ: " + topic));

        Object qs = root.get("quizzes");
        if (!(qs instanceof List<?> list) || list.isEmpty()) {
            throw new ContentException(fileName, "thiếu danh sách 'quizzes'");
        }
        List<ParsedQuiz> out = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> rawMap)) {
                throw new ContentException(fileName, "mỗi câu trắc nghiệm phải là một map YAML");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> q = (Map<String, Object>) rawMap;
            out.add(parseQuiz(fileName, topic, q));
        }
        return out;
    }

    private static ParsedQuiz parseQuiz(String fileName, String topic, Map<String, Object> q) {
        String id = requiredString(fileName, q, "id");
        String where = fileName + "#" + id;
        if (!id.matches("^qz-" + Pattern.quote(topic) + "-\\d{2,3}$")) {
            throw new ContentException(where, "id phải có dạng qz-" + topic + "-NN");
        }
        String level = requiredString(where, q, "level");
        Level lv = Level.fromSlug(level)
            .orElseThrow(() -> new ContentException(where, "level không hợp lệ: " + level));

        String kind = requiredString(where, q, "type");
        if (!kind.equals("single") && !kind.equals("multiple")) {
            throw new ContentException(where, "type phải là single hoặc multiple");
        }

        List<String> options = stringList(where, q, "options", true);
        if (options.size() != 4) {
            throw new ContentException(where, "cần đúng 4 phương án, hiện có " + options.size());
        }
        if (options.stream().distinct().count() != 4) {
            throw new ContentException(where, "các phương án không được trùng nhau");
        }

        List<Integer> answers = new ArrayList<>();
        for (String a : stringList(where, q, "answer", true)) {
            int idx = a.length() == 1 ? LETTERS.indexOf(a.charAt(0)) : -1;
            if (idx < 0) {
                throw new ContentException(where, "answer chỉ gồm A, B, C, D, hiện có '" + a + "'");
            }
            if (answers.contains(idx)) {
                throw new ContentException(where, "answer bị lặp: " + a);
            }
            answers.add(idx);
        }
        answers.sort(Integer::compare);
        if (kind.equals("single") && answers.size() != 1) {
            throw new ContentException(where, "câu chọn 1 phải có đúng 1 đáp án đúng");
        }
        if (kind.equals("multiple") && (answers.size() < 2 || answers.size() > 3)) {
            throw new ContentException(where, "câu chọn nhiều phải có 2–3 đáp án đúng");
        }

        String codeLang = null;
        String codeText = null;
        Object code = q.get("code");
        if (code != null) {
            if (!(code instanceof Map<?, ?> cm)) {
                throw new ContentException(where, "code phải là null hoặc {language, text}");
            }
            codeLang = asNonBlank(where, "code.language", cm.get("language"));
            codeText = asNonBlank(where, "code.text", cm.get("text")).stripTrailing();
        }

        Object art = q.get("article");
        String articleId = art == null ? null : asNonBlank(where, "article", art);

        return new ParsedQuiz(
            id, topic,
            requiredString(where, q, "subtopic"),
            level, lv.rank(), kind,
            stringList(where, q, "tags", true),
            requiredString(where, q, "question"),
            codeLang, codeText, options, List.copyOf(answers),
            requiredString(where, q, "explanation"),
            articleId);
    }

    // ------------------------------------------------------------- helpers

    private static String normalize(String raw) {
        String s = raw.replace("\r\n", "\n").replace("\r", "\n");
        return s.startsWith("﻿") ? s.substring(1) : s;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> loadMap(String fileName, String yaml) {
        try {
            Object o = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
            if (!(o instanceof Map<?, ?>)) {
                throw new ContentException(fileName, "YAML gốc phải là một map");
            }
            return (Map<String, Object>) o;
        } catch (YAMLException e) {
            throw new ContentException(fileName, "YAML lỗi: " + e.getMessage(), e);
        }
    }

    private static String requiredString(String where, Map<String, Object> m, String key) {
        return asNonBlank(where, key, m.get(key));
    }

    private static String asNonBlank(String where, String key, Object v) {
        if (!(v instanceof String s) || s.isBlank()) {
            throw new ContentException(where, "thiếu hoặc rỗng trường '" + key + "'");
        }
        return s.strip();
    }

    private static int requiredInt(String where, Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (!(v instanceof Number n) || n.intValue() <= 0) {
            throw new ContentException(where, "'" + key + "' phải là số nguyên dương");
        }
        return n.intValue();
    }

    private static LocalDate requiredDate(String where, Map<String, Object> m, String key) {
        Object v = m.get(key);
        try {
            if (v instanceof Date d) { // SnakeYAML đọc yyyy-MM-dd thành java.util.Date (UTC)
                return d.toInstant().atZone(ZoneOffset.UTC).toLocalDate();
            }
            if (v instanceof String s) {
                return LocalDate.parse(s.strip());
            }
        } catch (RuntimeException e) {
            throw new ContentException(where, "'" + key + "' không phải ngày hợp lệ (yyyy-MM-dd)", e);
        }
        throw new ContentException(where, "thiếu trường ngày '" + key + "'");
    }

    private static List<String> stringList(String where, Map<String, Object> m, String key, boolean nonEmpty) {
        Object v = m.get(key);
        if (v == null) {
            if (nonEmpty) {
                throw new ContentException(where, "thiếu danh sách '" + key + "'");
            }
            return List.of();
        }
        if (!(v instanceof List<?> list)) {
            throw new ContentException(where, "'" + key + "' phải là danh sách");
        }
        List<String> out = new ArrayList<>();
        for (Object o : list) {
            out.add(asNonBlank(where, key + "[]", o));
        }
        if (nonEmpty && out.isEmpty()) {
            throw new ContentException(where, "'" + key + "' không được rỗng");
        }
        return List.copyOf(out);
    }

    static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
