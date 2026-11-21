package com.interviewvault.tutor;

import com.interviewvault.domain.Topic;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.random.RandomGenerator;

/** Bốc ngẫu nhiên chủ đề (đều, không lặp chủ đề vừa hỏi), cấp độ (theo tỉ lệ) và góc hỏi. */
public final class QuestionPicker {

    public static final List<String> TOPICS = Arrays.stream(Topic.values()).map(Topic::slug).toList();
    public static final List<String> ANGLES = List.of("concept", "compare", "scenario", "debug", "design", "tradeoff");
    /** Cơ bản 30% · trung cấp 40% · nâng cao 25% · chuyên sâu 5%. */
    static final String[] LEVELS = {"basic", "intermediate", "advanced", "expert"};
    static final int[] LEVEL_WEIGHTS = {30, 40, 25, 5};

    private QuestionPicker() {}

    public static QuestionPick pick(String lastTopic, RandomGenerator rnd) {
        List<String> topics = new ArrayList<>(TOPICS);
        if (lastTopic != null && topics.size() > 1) topics.remove(lastTopic);
        String topic = topics.get(rnd.nextInt(topics.size()));
        int r = rnd.nextInt(100), acc = 0;
        String level = LEVELS[LEVELS.length - 1];
        for (int i = 0; i < LEVELS.length; i++) {
            acc += LEVEL_WEIGHTS[i];
            if (r < acc) { level = LEVELS[i]; break; }
        }
        String angle = ANGLES.get(rnd.nextInt(ANGLES.size()));
        return new QuestionPick(topic, level, angle);
    }
}
