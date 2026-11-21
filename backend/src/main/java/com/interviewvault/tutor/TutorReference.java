package com.interviewvault.tutor;

import java.util.List;

/** Đáp án mẫu AI sinh kèm câu hỏi: căn cứ để chấm, chỉ hiện cho người dùng khi phải xem đáp án. */
public record TutorReference(List<String> keyPoints, List<String> bonusPoints, List<String> pitfalls, String modelAnswer) {
    public TutorReference {
        keyPoints = keyPoints == null ? List.of() : List.copyOf(keyPoints);
        bonusPoints = bonusPoints == null ? List.of() : List.copyOf(bonusPoints);
        pitfalls = pitfalls == null ? List.of() : List.copyOf(pitfalls);
        modelAnswer = modelAnswer == null ? "" : modelAnswer;
    }
}
