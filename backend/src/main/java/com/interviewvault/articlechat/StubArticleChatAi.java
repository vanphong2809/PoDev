package com.interviewvault.articlechat;

import java.util.List;

/** MOCK: AI giả cho máy dev khi bật {@code TUTOR_AI_STUB=true} (xem docs/MOCK_DATA.md). Không gọi mạng. */
public class StubArticleChatAi implements ArticleChatAi {

    @Override
    public ChatReply reply(String model, String system, List<ChatTurn> turns, boolean webSearch) {
        String q = turns.get(turns.size() - 1).text();
        String title = system.lines().filter(l -> l.startsWith("Tiêu đề: ")).findFirst().map(l -> l.substring(9)).orElse("bài viết");
        // MOCK: câu trả lời cố định, chỉ để thử giao diện.
        String text = "**(AI giả — chế độ thử nghiệm)** Bạn hỏi: _" + q + "_\n\n"
            + "Theo bài **" + title + "**, đây là câu trả lời mẫu.\n\n**Bổ sung ngoài bài:** model `" + model + "`"
            + (webSearch ? " có tra cứu web." : ".");
        return new ChatReply(text, 0, 0, List.of());
    }

    @Override
    public boolean isConfigured() {
        return true;
    }
}
