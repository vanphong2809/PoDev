package com.interviewvault.tutor;

/** Hai việc AI làm trong Ôn tập với AI. Cài đặt: GPT (chính), Gemini (dự phòng), bọc bởi {@link FailoverTutorAi}. */
public interface TutorAi {

    AiResult<GeneratedQuestion> generateQuestion(QuestionRequest request);

    AiResult<GradeResult> grade(GradeRequest request);

    /** Có đủ cấu hình (khoá API) để gọi không. */
    boolean isConfigured();
}
