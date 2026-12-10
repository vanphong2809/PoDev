package com.interviewvault.articlechat;

import java.util.List;

/** Gọi model trả lời một lượt hội thoại. Cài đặt: {@link GeminiChatClient}, {@link StubArticleChatAi} (thử nghiệm). */
public interface ArticleChatAi {

    /**
     * @param model     mã model Gemini
     * @param system    chỉ dẫn hệ thống (kèm toàn văn bài viết)
     * @param turns     lịch sử + câu hỏi mới (phần tử cuối là của người dùng)
     * @param webSearch bật công cụ Google Search
     * @throws com.interviewvault.tutor.AiException khi lỗi
     */
    ChatReply reply(String model, String system, List<ChatTurn> turns, boolean webSearch);

    boolean isConfigured();
}
