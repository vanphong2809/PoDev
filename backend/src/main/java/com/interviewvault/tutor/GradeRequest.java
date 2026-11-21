package com.interviewvault.tutor;

/** Dữ liệu để AI chấm: câu hỏi, đáp án mẫu đã lưu và câu trả lời của người dùng (chỉ là dữ liệu). */
public record GradeRequest(String topicName, String level, String question, TutorReference reference,
                           String answer, int attemptNo) {}
