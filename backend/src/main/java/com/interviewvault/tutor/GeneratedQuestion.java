package com.interviewvault.tutor;

import java.util.List;

/** Câu hỏi AI sinh ra cùng đáp án mẫu và hai gợi ý (gợi ý 1 khái quát, gợi ý 2 cụ thể hơn). */
public record GeneratedQuestion(String question, TutorReference reference, List<String> hints) {
    public GeneratedQuestion {
        hints = hints == null ? List.of() : List.copyOf(hints);
    }
}
