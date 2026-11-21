package com.interviewvault.content;

import com.interviewvault.domain.Level;
import com.interviewvault.domain.Topic;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/** Phân tích và kiểm tra cấu trúc một file bài thi (id, 4 phương án, đáp án hợp lệ theo loại câu hỏi...). */
public final class ExamParser {

    private static final String LETTERS = "ABCD";
    private static final Pattern EXAM_ID = Pattern.compile("^exam-\\d{2}$");

    private ExamParser() {}

    @SuppressWarnings("unchecked")
    public static ParsedExam parse(String fileName, String raw) {
        Map<String, Object> root;
        try {
            Object o = new Yaml(new SafeConstructor(new LoaderOptions())).load(raw);
            if (!(o instanceof Map<?, ?>)) {
                throw new ContentException(fileName, "YAML gốc phải là một map");
            }
            root = (Map<String, Object>) o;
        } catch (YAMLException e) {
            throw new ContentException(fileName, "YAML lỗi: " + e.getMessage(), e);
        }
        String id = str(fileName, root, "id");
        if (!EXAM_ID.matcher(id).matches()) {
            throw new ContentException(fileName, "id phải có dạng exam-NN");
        }
        Object qs = root.get("questions");
        if (!(qs instanceof List<?> list) || list.isEmpty()) {
            throw new ContentException(fileName, "thiếu danh sách 'questions'");
        }
        List<ParsedExam.Q> out = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m)) {
                throw new ContentException(fileName, "mỗi câu hỏi phải là một map YAML");
            }
            ParsedExam.Q q = question(fileName, id, (Map<String, Object>) m);
            if (!seen.add(q.id())) {
                throw new ContentException(fileName, "id câu hỏi bị lặp: " + q.id());
            }
            out.add(q);
        }
        return new ParsedExam(id, str(fileName, root, "title"), str(fileName, root, "description"), out);
    }

    @SuppressWarnings("unchecked")
    private static ParsedExam.Q question(String file, String examId, Map<String, Object> q) {
        String id = str(file, q, "id");
        String where = file + "#" + id;
        if (!id.matches("^ex" + examId.substring(5) + "-\\d{2}$")) {
            throw new ContentException(where, "id câu hỏi phải có dạng ex" + examId.substring(5) + "-NN");
        }
        String topic = str(where, q, "topic");
        Topic.fromSlug(topic).orElseThrow(() -> new ContentException(where, "topic không hợp lệ: " + topic));
        String level = str(where, q, "level");
        Level.fromSlug(level).orElseThrow(() -> new ContentException(where, "level không hợp lệ: " + level));
        String kind = str(where, q, "type");
        if (!kind.equals("single") && !kind.equals("multiple")) {
            throw new ContentException(where, "type phải là single hoặc multiple");
        }
        Object opts = q.get("options");
        if (!(opts instanceof List<?> ol) || ol.size() != 4 || ol.stream().anyMatch(x -> !(x instanceof String s) || s.isBlank())) {
            throw new ContentException(where, "cần đúng 4 phương án dạng chuỗi");
        }
        List<String> options = ((List<String>) ol).stream().map(String::strip).toList();
        if (options.stream().distinct().count() != 4) {
            throw new ContentException(where, "các phương án không được trùng nhau");
        }
        Object ans = q.get("answer");
        if (!(ans instanceof List<?> al) || al.isEmpty()) {
            throw new ContentException(where, "thiếu 'answer'");
        }
        List<Integer> answers = new ArrayList<>();
        for (Object a : al) {
            int idx = a instanceof String s && s.length() == 1 ? LETTERS.indexOf(s.charAt(0)) : -1;
            if (idx < 0 || answers.contains(idx)) {
                throw new ContentException(where, "answer chỉ gồm A–D, không lặp: " + a);
            }
            answers.add(idx);
        }
        answers.sort(Integer::compare);
        if (kind.equals("single") && answers.size() != 1) {
            throw new ContentException(where, "câu chọn 1 phải có đúng 1 đáp án");
        }
        if (kind.equals("multiple") && (answers.size() < 2 || answers.size() > 3)) {
            throw new ContentException(where, "câu chọn nhiều phải có 2–3 đáp án đúng");
        }
        boolean mustKnow = Boolean.TRUE.equals(q.get("must_know"));
        Object src = q.get("source_quiz");
        return new ParsedExam.Q(id, topic, level, kind, mustKnow, src instanceof String s ? s : null,
            str(where, q, "question"), options, answers, str(where, q, "explanation"));
    }

    private static String str(String where, Map<String, Object> m, String key) {
        if (!(m.get(key) instanceof String s) || s.isBlank()) {
            throw new ContentException(where, "thiếu hoặc rỗng trường '" + key + "'");
        }
        return s.strip();
    }
}
